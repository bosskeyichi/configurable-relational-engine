package com.campus.ai.nl2sql;

import com.campus.ai.common.BizException;
import com.campus.ai.common.ErrorCode;
import com.campus.ai.config.AiProperties;
import com.campus.ai.llm.ModelRouter;
import com.campus.ai.llm.PromptBuilder;
import com.campus.ai.repository.Nl2sqlLogRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * NL2SQL 端到端编排（{@code POST /api/ai/nl2sql}，API 契约 §6.1）。
 *
 * <p>流水线：<b>问句校验 → 模型生成 → L1/L2/L3 校验 → L4 执行 → 图表建议 → 全量审计</b>。
 * 任一环节失败都会写 {@code nl2sql_log} 并返回契约错误码（60002/60003/60001）。</p>
 *
 * <p>性能：ADR-01 要求端到端 ≤15s；这里不额外加缓存，靠 7B-Q4 + 温度 0.3 + LIMIT 压住。</p>
 */
@Service
public class Nl2sqlService {

    private static final Logger log = LoggerFactory.getLogger(Nl2sqlService.class);

    private final ModelRouter modelRouter;
    private final PromptBuilder promptBuilder;
    private final SqlGuard guard;
    private final ReadOnlySqlExecutor executor;
    private final Nl2sqlLogRepository logRepository;
    private final AiProperties props;

    public Nl2sqlService(ModelRouter modelRouter, PromptBuilder promptBuilder, SqlGuard guard,
                         ReadOnlySqlExecutor executor, Nl2sqlLogRepository logRepository, AiProperties props) {
        this.modelRouter = modelRouter;
        this.promptBuilder = promptBuilder;
        this.guard = guard;
        this.executor = executor;
        this.logRepository = logRepository;
        this.props = props;
    }

    /**
     * 自然语言 → SQL → 结果集。
     *
     * @param userId   提问人（审计用）
     * @param question 中文问句（5–200 字）
     * @param maxRows  期望行数（默认 200，硬上限 1000）
     */
    public Map<String, Object> query(long userId, String question, Integer maxRows) {
        // ① 问句校验（API 契约 §6.1：5–200 字）
        String q = question == null ? "" : question.trim();
        if (q.length() < 5 || q.length() > 200) {
            throw new BizException(ErrorCode.PARAM_INVALID, "问句长度须为 5–200 字");
        }

        // ② 模型生成 SQL
        String rawSql;
        String modelUsed;
        try {
            ModelRouter.LlmResult r = modelRouter.chat(promptBuilder.nl2sqlSystemPrompt(), promptBuilder.nl2sqlUserPrompt(q));
            rawSql = r.getContent();
            modelUsed = r.getModel();
        } catch (ModelRouter.LlmException e) {
            logRepository.save(userId, q, null, false, null, "模型调用失败", 0, 0, false, e.getMessage(), e.getModel());
            throw new BizException(e.isUnavailable() ? ErrorCode.AI_MODEL_UNAVAILABLE : ErrorCode.AI_TIMEOUT, e.getMessage());
        }

        // ③ L1/L2/L3 校验
        String safeSql;
        try {
            safeSql = guard.validate(rawSql);
        } catch (SqlGuard.SqlRejectedException e) {
            logRepository.save(userId, q, rawSql, false, e.getLayer(), e.getReason(), 0, 0, false, e.getMessage(), modelUsed);
            throw new BizException(ErrorCode.SQL_REJECTED, e.getLayer() + "：" + e.getReason());
        }

        // ④ L4 执行（超时/行数/只读）
        int limit = Math.min(maxRows == null ? props.getSqlDefaultRows() : maxRows, props.getSqlMaxRows());
        ReadOnlySqlExecutor.QueryResult result;
        try {
            result = executor.execute(safeSql, limit);
        } catch (ReadOnlySqlExecutor.SqlRejectedException first) {
            // 语法/列名错误 → 把错误回喂模型做一次自我修正（仍走完整四层校验，不放宽任何规则）；
            // 超时属于资源问题，不再重试，直接 60003。
            if (first.isTimeout()) {
                logRepository.save(userId, q, safeSql, true, first.getLayer(), first.getReason(), 0, 0, false,
                        first.getMessage(), modelUsed);
                throw new BizException(ErrorCode.AI_TIMEOUT, first.getReason());
            }
            log.info("SQL 执行失败，触发一次自我修正：{}；本次已执行的 SQL（长度 {}）：{}",
                    first.getReason(), safeSql == null ? -1 : safeSql.length(), safeSql);
            String repaired;
            try {
                ModelRouter.LlmResult fix = modelRouter.chat(promptBuilder.nl2sqlSystemPrompt(),
                        promptBuilder.nl2sqlUserPrompt(q) + "\n\n上一次生成的 SQL 报错：" + first.getReason()
                                + "\n上一次的 SQL：\n" + safeSql
                                + "\n请修正后重新输出一条可直接执行、只含真实列的 SELECT。");
                String fixRaw = fix.getContent();
                log.info("自我修正返回原文（长度 {}）：{}", fixRaw == null ? -1 : fixRaw.length(), fixRaw);
                // 修正结果为空时不能往下传：guard.validate 会对 null/空白抛 "SQL 为空"，
                // 那条消息会被当成"模型又写错了"，掩盖真正的失败原因是"模型这次没给出内容"。
                // 更糟的是若把空串直接送去 execute，就是拿空语句打库，报错还会盖掉首次的真实原因。
                if (fixRaw == null || fixRaw.isBlank()) {
                    logRepository.save(userId, q, safeSql, true, first.getLayer(), first.getReason(), 0, 0, false,
                            "自我修正返回空内容；首次失败原因：" + first.getReason(), modelUsed);
                    throw new BizException(ErrorCode.SQL_REJECTED,
                            "模型未能给出修正后的 SQL（返回为空）。首次执行失败原因：" + first.getReason());
                }
                repaired = guard.validate(fixRaw);
                modelUsed = fix.getModel();
            } catch (ModelRouter.LlmException me) {
                logRepository.save(userId, q, safeSql, true, first.getLayer(), first.getReason(), 0, 0, false,
                        first.getMessage(), modelUsed);
                throw new BizException(me.isUnavailable() ? ErrorCode.AI_MODEL_UNAVAILABLE : ErrorCode.AI_TIMEOUT,
                        me.getMessage());
            } catch (SqlGuard.SqlRejectedException rej) {
                logRepository.save(userId, q, safeSql, false, rej.getLayer(), rej.getReason(), 0, 0, false,
                        first.getMessage(), modelUsed);
                throw new BizException(ErrorCode.SQL_REJECTED, rej.getLayer() + "：" + rej.getReason());
            }
            // repaired 已经过 guard.validate，非空且通过 L1-L3；这里再断言一次不是多余的：
            // validate 的契约是"通过即合法"，但若将来有人改了 validate 的返回分支，
            // 空串会静默流到 execute。宁可在这里失败，也不要用空语句打库。
            if (repaired == null || repaired.isBlank()) {
                logRepository.save(userId, q, safeSql, false, "L1", "修正后 SQL 为空", 0, 0, false,
                        first.getReason(), modelUsed);
                throw new BizException(ErrorCode.SQL_REJECTED,
                        "修正后的 SQL 为空，未执行。首次执行失败原因：" + first.getReason());
            }
            try {
                result = executor.execute(repaired, limit);
                safeSql = repaired;
            } catch (ReadOnlySqlExecutor.SqlRejectedException second) {
                logRepository.save(userId, q, repaired, true, second.getLayer(), second.getReason(), 0, 0, false,
                        second.getMessage(), modelUsed);
                throw new BizException(second.isTimeout() ? ErrorCode.AI_TIMEOUT : ErrorCode.SQL_REJECTED,
                        second.getReason());
            }
        }

        // ⑤ 审计 + 响应
        logRepository.save(userId, q, safeSql, true, null, null, result.getExecMs(),
                result.getRows().size(), true, null, modelUsed);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sql", safeSql);
        data.put("columns", result.getColumns());
        data.put("rows", result.rowsAsArrays());
        data.put("rowCount", result.getRows().size());
        data.put("execMs", result.getExecMs());
        data.put("truncated", result.isTruncated());
        data.put("chartSuggestion", chartSuggestion(result.getColumns(), result.getRows().size()));
        data.put("explanation", explain(safeSql));
        data.put("modelUsed", modelUsed);
        data.put("dataAsOf", java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        return data;
    }

    /** 图表建议：单维度 + 单数值 → 柱状/饼图；时间维度 → 折线。前端可直接渲染。 */
    Map<String, Object> chartSuggestion(java.util.List<String> columns, int rowCount) {
        Map<String, Object> chart = new LinkedHashMap<>();
        if (columns.isEmpty()) {
            chart.put("type", "table");
            return chart;
        }
        String x = columns.get(0);
        String y = columns.size() > 1 ? columns.get(1) : columns.get(0);
        String lower = x.toLowerCase(Locale.ROOT);
        String type;
        if (lower.contains("date") || lower.contains("time") || lower.contains("日") || lower.contains("月")) {
            type = "line";
        } else if (rowCount <= 6 && columns.size() == 2) {
            type = "pie";
        } else {
            type = "bar";
        }
        chart.put("type", type);
        chart.put("x", x);
        chart.put("y", y);
        return chart;
    }

    /** 一句话解释（不调模型，按 SQL 结构推断，避免额外推理开销）。 */
    String explain(String sql) {
        String upper = sql.toUpperCase(Locale.ROOT);
        boolean agg = upper.contains("COUNT(") || upper.contains("SUM(") || upper.contains("AVG(");
        boolean group = upper.contains("GROUP BY");
        if (agg && group) {
            return "按维度聚合统计";
        }
        if (agg) {
            return "汇总统计";
        }
        return "明细查询";
    }
}
