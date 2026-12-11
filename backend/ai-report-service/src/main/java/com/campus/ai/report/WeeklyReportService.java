package com.campus.ai.service;

import com.campus.ai.common.BizException;
import com.campus.ai.common.ErrorCode;
import com.campus.ai.llm.ModelRouter;
import com.campus.ai.llm.PromptBuilder;
import com.campus.ai.repository.WeeklyReportRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 校园活跃度周报（{@code POST /api/ai/weekly-report}，API 契约 §6.4）。
 *
 * <p>只读聚合数据（{@code v_consume_daily} / {@code v_warning_stats} / {@code v_course_popularity}），
 * <b>禁止推测</b>（架构 §9.3），输出结构化 sections 便于前端直接渲染成报告页。</p>
 */
@Service
public class WeeklyReportService {

    private static final Logger log = LoggerFactory.getLogger(WeeklyReportService.class);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final WeeklyReportRepository repository;
    private final ModelRouter modelRouter;
    private final PromptBuilder promptBuilder;
    private final ObjectMapper mapper;

    public WeeklyReportService(WeeklyReportRepository repository, ModelRouter modelRouter,
                               PromptBuilder promptBuilder, ObjectMapper mapper) {
        this.repository = repository;
        this.modelRouter = modelRouter;
        this.promptBuilder = promptBuilder;
        this.mapper = mapper;
    }

    public Map<String, Object> generate(String weekStartRaw, String scope) {
        LocalDate weekStart;
        try {
            weekStart = weekStartRaw == null || weekStartRaw.isBlank()
                    ? LocalDate.now().minusDays(7) : LocalDate.parse(weekStartRaw);
        } catch (Exception e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "weekStart 格式应为 yyyy-MM-dd");
        }
        LocalDate weekEnd = weekStart.plusDays(6);
        Map<String, Object> agg = repository.aggregate(weekStart, weekEnd);
        if (agg == null || agg.isEmpty()) {
            throw new BizException(ErrorCode.PORTRAIT_NOT_READY, "该周无聚合数据（需先跑完 Spark 批处理）");
        }

        String prompt = "统计周期：" + weekStart + " ~ " + weekEnd + "\n范围：" + (scope == null ? "ALL" : scope)
                + "\n聚合数据（真实，只可引用）：\n" + formatAgg(agg);
        String content;
        String modelUsed;
        try {
            ModelRouter.LlmResult r = modelRouter.chat(promptBuilder.weeklySystemPrompt(), prompt);
            content = r.getContent();
            modelUsed = r.getModel();
        } catch (ModelRouter.LlmException e) {
            throw new BizException(e.isUnavailable() ? ErrorCode.AI_MODEL_UNAVAILABLE : ErrorCode.AI_TIMEOUT, e.getMessage());
        }

        Map<String, Object> data = new LinkedHashMap<>();
        JsonNode node = parseJson(content);
        data.put("title", node.path("title").asText("第 " + weekStart.getDayOfYear() / 7 + " 周校园活跃度周报"));
        List<Map<String, Object>> sections = new ArrayList<>();
        node.path("sections").forEach(s -> {
            Map<String, Object> sec = new LinkedHashMap<>();
            sec.put("heading", s.path("heading").asText());
            sec.put("content", s.path("content").asText());
            sections.add(sec);
        });
        if (sections.isEmpty()) {
            sections.add(fallbackSection("整体活跃度", agg));
        }
        data.put("sections", sections);
        data.put("conclusion", node.path("conclusion").asText("本周各项指标详见聚合数据。"));
        data.put("dataAsOf", FMT.format(LocalDateTime.now()));
        data.put("modelUsed", modelUsed);
        data.put("weekStart", weekStart.toString());
        data.put("weekEnd", weekEnd.toString());
        data.put("rawAggregation", agg);
        data.put("disclaimer", "本报告由 AI 基于平台聚合数据生成，仅供运营参考。");
        return data;
    }

    private String formatAgg(Map<String, Object> agg) {
        StringBuilder sb = new StringBuilder();
        agg.forEach((k, v) -> sb.append("- ").append(k).append("：").append(v).append('\n'));
        return sb.toString();
    }

    private Map<String, Object> fallbackSection(String heading, Map<String, Object> agg) {
        Map<String, Object> sec = new LinkedHashMap<>();
        sec.put("heading", heading);
        sec.put("content", formatAgg(agg));
        return sec;
    }

    private JsonNode parseJson(String content) {
        try {
            String s = content.trim();
            int start = s.indexOf('{');
            int end = s.lastIndexOf('}');
            if (start >= 0 && end > start) {
                s = s.substring(start, end + 1);
            }
            return mapper.readTree(s);
        } catch (Exception e) {
            log.warn("周报 JSON 解析失败: {}", e.getMessage());
            return mapper.createObjectNode();
        }
    }
}
