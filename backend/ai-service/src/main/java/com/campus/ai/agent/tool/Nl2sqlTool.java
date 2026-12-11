package com.campus.ai.agent.tool;

import com.campus.ai.agent.AgentTool;
import com.campus.ai.agent.AgentTrace;
import com.campus.ai.common.BizException;
import com.campus.ai.common.ErrorCode;
import com.campus.ai.nl2sql.Nl2sqlService;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工具：把结构化问句翻译成只读 SQL 并执行。
 *
 * <h3>为什么它算「不可用就降级」而不是「失败就重试」</h3>
 * 这条链路前面有四层 SQL 校验和只读执行器。模型不可用（60001/60003）时重试没有意义；
 * SQL 被校验拒绝（60002）时是模型写错了，重试才有意义——但重试由 Nl2sqlService 内部的
 * 自我修正负责，编排层不该叠第二层重试，否则一次问句会打出 2×2 次模型调用。
 *
 * <h3>为什么只回摘要不回整表</h3>
 * 观察结果要回喂模型。把 200 行结果灌回去既挤爆小模型上下文，又引诱它去「统计」这些行——
 * 而统计应该由 SQL 的聚合出。所以这里只回列名、行数与前若干行。
 */
@Component
public class Nl2sqlTool implements AgentTool {

    public static final String NAME = "nl2sql";

    /** 回喂给模型的最大行数。统计应由 SQL 聚合完成，不靠模型数数。 */
    static final int FEED_ROWS = 5;

    private final Nl2sqlService service;

    public Nl2sqlTool(Nl2sqlService service) {
        this.service = service;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "把关于选课、成绩、社团的结构化问句翻译成只读 SQL 并执行。参数 question 必填（5-200 字），"
                + "可选 maxRows。返回列名、行数与前几行。";
    }

    @Override
    public Map<String, String> parameters() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("question", "结构化问句，例如「统计每个社团的人数」");
        p.put("maxRows", "可选，期望行数，默认 200，上限 1000");
        return p;
    }

    @Override
    public boolean available() {
        return service != null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public ToolResult execute(Map<String, Object> arguments) {
        String question = str(arguments.get("question"));
        if (question == null || question.isBlank()) {
            return ToolResult.rejected("缺少 question");
        }
        if (question.length() < 5 || question.length() > 200) {
            return ToolResult.rejected("question 长度须为 5-200 字，收到 " + question.length());
        }
        Integer maxRows = null;
        Object rawRows = arguments.get("maxRows");
        if (rawRows != null) {
            try {
                maxRows = Integer.parseInt(String.valueOf(rawRows));
            } catch (NumberFormatException e) {
                return ToolResult.rejected("maxRows 不是整数：" + rawRows);
            }
        }

        try {
            Map<String, Object> r = service.query(0L, question, maxRows);
            StringBuilder sb = new StringBuilder();
            sb.append("sql=").append(r.get("sql")).append(" | rows=").append(r.get("rowCount"));
            Object cols = r.get("columns");
            if (cols != null) {
                sb.append(" | columns=").append(cols);
            }
            Object rows = r.get("rows");
            if (rows instanceof java.util.List<?> list) {
                sb.append(" | sample=");
                for (int i = 0; i < Math.min(list.size(), FEED_ROWS); i++) {
                    Object row = list.get(i);
                    if (row instanceof Map) {
                        sb.append(((Map<String, Object>) row).entrySet().stream()
                                .map(e -> e.getKey() + "=" + e.getValue())
                                .reduce((a, b) -> a + "," + b).orElse("")).append(" ; ");
                    } else {
                        sb.append(row).append(" ; ");
                    }
                }
            }
            return ToolResult.ok(sb.toString());
        } catch (BizException e) {
            // 60001/60003 是模型或超时问题 → 不可用；60002 是 SQL 被拒 → 这次调用不合法。
            ErrorCode code = e.getErrorCode();
            if (code == ErrorCode.AI_MODEL_UNAVAILABLE || code == ErrorCode.AI_TIMEOUT) {
                return new ToolResult(false, "模型不可用：" + e.getMessage(), AgentTrace.Outcome.UNAVAILABLE);
            }
            if (code == ErrorCode.SQL_REJECTED) {
                return ToolResult.rejected("SQL 被安全校验拒绝：" + e.getMessage());
            }
            return ToolResult.rejected("查询失败：" + e.getMessage());
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
