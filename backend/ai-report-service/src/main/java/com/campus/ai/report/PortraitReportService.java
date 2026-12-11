package com.campus.ai.service;

import com.campus.ai.common.BizException;
import com.campus.ai.common.ErrorCode;
import com.campus.ai.llm.ModelRouter;
import com.campus.ai.llm.PromptBuilder;
import com.campus.ai.repository.PortraitRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能画像报告（{@code POST /api/ai/portrait/{studentId}}，API 契约 §6.2）。
 *
 * <p><b>项目负责人确认 Q-K 落地</b>：Prompt 只注入真实指标，禁止模型自造数字；输出强制带
 * {@code disclaimer} 免责声明；{@code dataAsOf} 标明是 T+1 批处理结果（ADR-09）。</p>
 *
 * <p>数据来源：读取 {@code campus_user.student_portrait} 宽表（只读），模型只负责「把数字翻译成人话」。</p>
 */
@Service
public class PortraitReportService {

    private static final Logger log = LoggerFactory.getLogger(PortraitReportService.class);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    public static final String DISCLAIMER = "本报告由 AI 基于历史数据生成，仅供参考，不作为学业评价依据。";

    private final PortraitRepository repository;
    private final ModelRouter modelRouter;
    private final PromptBuilder promptBuilder;
    private final ObjectMapper mapper;

    public PortraitReportService(PortraitRepository repository, ModelRouter modelRouter,
                                 PromptBuilder promptBuilder, ObjectMapper mapper) {
        this.repository = repository;
        this.modelRouter = modelRouter;
        this.promptBuilder = promptBuilder;
        this.mapper = mapper;
    }

    public Map<String, Object> generate(long studentId) {
        Map<String, Object> metrics = repository.findPortrait(studentId);
        if (metrics == null) {
            throw new BizException(ErrorCode.PORTRAIT_NOT_READY, "画像未生成或学生不存在");
        }

        // 只注入真实指标（Q-K：禁止模型自造数字）
        String metricsBlock = "学生画像指标（真实数据，只可引用）：\n" + formatMetrics(metrics);
        String content;
        String modelUsed;
        try {
            ModelRouter.LlmResult r = modelRouter.chat(promptBuilder.portraitSystemPrompt(), metricsBlock);
            content = r.getContent();
            modelUsed = r.getModel();
        } catch (ModelRouter.LlmException e) {
            throw new BizException(e.isUnavailable() ? ErrorCode.AI_MODEL_UNAVAILABLE : ErrorCode.AI_TIMEOUT, e.getMessage());
        }

        JsonNode parsed = parseJson(content);
        List<String> highlights = toStringList(parsed.path("highlights"));
        List<String> suggestions = toStringList(parsed.path("suggestions"));
        String summary = parsed.path("summary").asText(fallbackSummary(metrics));

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("gpa", metrics.get("gpa"));
        snapshot.put("potentialScore", metrics.get("potentialScore"));
        snapshot.put("activityLevel", metrics.get("activityLevel"));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("studentId", studentId);
        data.put("generatedAt", LocalDateTime.now().format(FMT));
        data.put("summary", summary);
        data.put("highlights", highlights);
        data.put("suggestions", suggestions);
        data.put("metricsSnapshot", snapshot);
        data.put("dataAsOf", String.valueOf(metrics.getOrDefault("dataAsOf", "")));
        data.put("disclaimer", DISCLAIMER);
        data.put("modelUsed", modelUsed);

        repository.saveReport(studentId, summary, highlights, suggestions, snapshot,
                String.valueOf(metrics.getOrDefault("dataAsOf", "")), DISCLAIMER, modelUsed);
        return data;
    }

    private String formatMetrics(Map<String, Object> m) {
        StringBuilder sb = new StringBuilder();
        sb.append("- 学号：").append(m.get("studentId")).append('\n');
        sb.append("- 姓名：").append(m.get("name")).append('\n');
        sb.append("- 学院/专业/班级：").append(m.get("deptName")).append(" / ")
                .append(m.get("majorName")).append(" / ").append(m.get("className")).append('\n');
        sb.append("- GPA：").append(m.get("gpa")).append('\n');
        sb.append("- 潜力评分（0-100）：").append(m.get("potentialScore")).append('\n');
        sb.append("- 活跃度等级：").append(m.get("activityLevel")).append('\n');
        sb.append("- 兴趣标签：").append(m.get("interestTags")).append('\n');
        sb.append("- 社群标签：").append(m.get("communityLabel")).append('\n');
        sb.append("- 挂科门数：").append(m.get("failCourseCount")).append('\n');
        sb.append("- 近30天日均消费（元）：").append(m.get("consumeAvg30d")).append('\n');
        sb.append("- 近90天借阅次数：").append(m.get("borrowCount90d")).append('\n');
        sb.append("- 数据截止：").append(m.get("dataAsOf")).append('\n');
        return sb.toString();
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
            log.warn("画像报告 JSON 解析失败，降级为纯文本摘要: {}", e.getMessage());
            var node = mapper.createObjectNode();
            node.put("summary", content.length() > 300 ? content.substring(0, 300) : content);
            return node;
        }
    }

    private List<String> toStringList(JsonNode arr) {
        List<String> out = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            arr.forEach(n -> out.add(n.asText()));
        }
        return out;
    }

    private String fallbackSummary(Map<String, Object> m) {
        BigDecimal potential = m.get("potentialScore") instanceof BigDecimal b ? b : BigDecimal.ZERO;
        return "该生 GPA " + m.get("gpa") + "，潜力评分 " + potential.toPlainString()
                + "，活跃度 " + m.get("activityLevel") + "。";
    }
}
