package com.campus.ai.service;

import com.campus.ai.config.AiProperties;
import com.campus.ai.llm.ModelRouter;
import com.campus.ai.llm.PromptBuilder;
import com.campus.ai.repository.ModerateLogRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 内容审核（{@code POST /api/ai/moderate}，API 契约 §6.3）。
 *
 * <p><b>项目负责人确认 Q-I / ADR-13 落地</b>：不新建社区服务；默认引擎 {@code STATIC_WORDS}
 * —— 本地敏感词表，毫秒级、零显存占用；可选 {@code engine=LLM} 仅管理员后台手动触发。
 * {@code suggestion} ∈ PASS|REVIEW|REJECT，<b>只做建议，不自动阻断</b>（原文 P50「辅助人工审核」）。</p>
 *
 * <p>隐私：审计日志只存文本 md5（{@code moderate_log.text_md5}），不存原文。</p>
 */
@Service
public class ModerationService {

    private final AiProperties props;
    private final ModelRouter modelRouter;
    private final PromptBuilder promptBuilder;
    private final ModerateLogRepository logRepository;
    private final ObjectMapper mapper;

    public ModerationService(AiProperties props, ModelRouter modelRouter, PromptBuilder promptBuilder,
                             ModerateLogRepository logRepository, ObjectMapper mapper) {
        this.props = props;
        this.modelRouter = modelRouter;
        this.promptBuilder = promptBuilder;
        this.logRepository = logRepository;
        this.mapper = mapper;
    }

    /**
     * @param text  待审文本
     * @param scene SIGNATURE|NOTICE|OTHER
     * @param engine STATIC_WORDS（默认）| LLM（管理员手动）
     * @param userId 操作人（审计）
     */
    public Map<String, Object> moderate(long userId, String text, String scene, String engine) {
        String eng = (engine == null || engine.isBlank()) ? "STATIC_WORDS" : engine.trim().toUpperCase(Locale.ROOT);
        Map<String, Object> result = "LLM".equals(eng) ? llmModerate(text) : staticModerate(text);
        // engine 字段反映「实际生效的引擎」：LLM 失败降级时这里会是 STATIC_WORDS（便于审计与前端提示）
        String usedEngine = String.valueOf(result.getOrDefault("engine", eng));
        logRepository.save(userId, scene, text, String.valueOf(result.get("riskLevel")),
                String.join(",", (List<String>) result.get("hitWords")), String.valueOf(result.get("suggestion")), usedEngine);
        return result;
    }

    /** 静态敏感词（默认路径，ADR-13）。 */
    private Map<String, Object> staticModerate(String text) {
        String t = text == null ? "" : text.toLowerCase(Locale.ROOT);
        List<String> hits = new ArrayList<>();
        for (String w : props.getSensitiveWords()) {
            if (!w.isBlank() && t.contains(w.toLowerCase(Locale.ROOT))) {
                hits.add(w);
            }
        }
        String risk;
        String suggestion;
        boolean needReview;
        if (hits.size() >= 2) {
            risk = "HIGH";
            suggestion = "REJECT";
            needReview = true;
        } else if (hits.size() == 1) {
            risk = "MEDIUM";
            suggestion = "REVIEW";
            needReview = true;
        } else {
            risk = "LOW";
            suggestion = "PASS";
            needReview = false;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("riskLevel", risk);
        m.put("hitWords", hits);
        m.put("sentiment", sentimentOf(t));
        m.put("suggestion", suggestion);
        m.put("needManualReview", needReview);
        m.put("engine", "STATIC_WORDS");
        return m;
    }

    /** LLM 增强（管理员手动触发，占用推理并发）。失败时降级回静态词，绝不阻断业务。 */
    private Map<String, Object> llmModerate(String text) {
        try {
            ModelRouter.LlmResult r = modelRouter.chat(promptBuilder.moderateSystemPrompt(),
                    "待审文本：" + (text == null ? "" : text));
            String s = r.getContent().trim();
            int start = s.indexOf('{');
            int end = s.lastIndexOf('}');
            if (start >= 0 && end > start) {
                s = s.substring(start, end + 1);
            }
            JsonNode node = mapper.readTree(s);
            List<String> hits = new ArrayList<>();
            node.path("categories").forEach(n -> hits.add(n.asText()));
            Map<String, Object> m = new LinkedHashMap<>();
            String risk = node.path("riskLevel").asText("LOW");
            m.put("riskLevel", risk);
            m.put("hitWords", hits);
            m.put("sentiment", node.path("sentiment").asText("NEUTRAL"));
            m.put("suggestion", node.path("suggestion").asText("REVIEW"));
            m.put("needManualReview", !"LOW".equalsIgnoreCase(risk));
            m.put("engine", "LLM");
            return m;
        } catch (Exception e) {
            Map<String, Object> fallback = staticModerate(text);
            fallback.put("engine", "STATIC_WORDS");
            fallback.put("llmError", e.getMessage());
            return fallback;
        }
    }

    /** 极简情感判定（静态档，不调模型）：命中正面/负面词表给倾向，否则中性。 */
    private String sentimentOf(String lowerText) {
        List<String> positive = List.of("优秀", "感谢", "喜欢", "很棒", "加油", "开心");
        List<String> negative = List.of("难过", "糟糕", "讨厌", "崩溃", "焦虑", "失败");
        long pos = positive.stream().filter(lowerText::contains).count();
        long neg = negative.stream().filter(lowerText::contains).count();
        if (pos > neg) {
            return "POSITIVE";
        }
        if (neg > pos) {
            return "NEGATIVE";
        }
        return "NEUTRAL";
    }
}
