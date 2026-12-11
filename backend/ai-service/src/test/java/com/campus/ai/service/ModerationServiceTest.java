package com.campus.ai.service;

import com.campus.ai.config.AiProperties;
import com.campus.ai.llm.ModelRouter;
import com.campus.ai.llm.PromptBuilder;
import com.campus.ai.repository.ModerateLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 内容审核静态词引擎测试（ADR-13：engine=STATIC_WORDS 默认路径）。
 *
 * <p>验证「只在建议层面判定、不自动阻断」这一确认口径。</p>
 */
class ModerationServiceTest {

    private ModerationService service;

    @BeforeEach
    void setUp() {
        AiProperties props = new AiProperties();
        props.setSensitiveWords(List.of("代考", "论文代写", "刷单"));
        ModelRouter router = mock(ModelRouter.class);
        PromptBuilder builder = new PromptBuilder(props);
        ModerateLogRepository repo = mock(ModerateLogRepository.class);
        doNothing().when(repo).save(anyLong(), any(), any(), any(), any(), any(), any());
        service = new ModerationService(props, router, builder, repo, new ObjectMapper());
    }

    @Test
    @DisplayName("无敏感词 → LOW / PASS / 无需人工复核")
    void cleanText() {
        Map<String, Object> r = service.moderate(1L, "今天图书馆人很多，学习氛围很好", "SIGNATURE", "STATIC_WORDS");
        assertEquals("LOW", r.get("riskLevel"));
        assertEquals("PASS", r.get("suggestion"));
        assertEquals(Boolean.FALSE, r.get("needManualReview"));
        assertEquals("STATIC_WORDS", r.get("engine"));
    }

    @Test
    @DisplayName("命中 1 个敏感词 → MEDIUM / REVIEW / 需人工复核")
    void singleHit() {
        Map<String, Object> r = service.moderate(1L, "有人可以代考吗", "NOTICE", "STATIC_WORDS");
        assertEquals("MEDIUM", r.get("riskLevel"));
        assertEquals("REVIEW", r.get("suggestion"));
        assertEquals(Boolean.TRUE, r.get("needManualReview"));
        assertTrue(((List<?>) r.get("hitWords")).contains("代考"));
    }

    @Test
    @DisplayName("命中 ≥2 个敏感词 → HIGH / REJECT（仍只是建议，不自动阻断）")
    void multipleHits() {
        Map<String, Object> r = service.moderate(1L, "代考 论文代写 刷单 都能做", "OTHER", "STATIC_WORDS");
        assertEquals("HIGH", r.get("riskLevel"));
        assertEquals("REJECT", r.get("suggestion"));
        assertEquals(3, ((List<?>) r.get("hitWords")).size());
    }

    @Test
    @DisplayName("情感倾向识别（不调模型）")
    void sentiment() {
        Map<String, Object> pos = service.moderate(1L, "这次活动很棒，感谢组织", "OTHER", "STATIC_WORDS");
        assertEquals("POSITIVE", pos.get("sentiment"));
        Map<String, Object> neg = service.moderate(1L, "最近很焦虑，感觉要崩溃了", "OTHER", "STATIC_WORDS");
        assertEquals("NEGATIVE", neg.get("sentiment"));
    }

    @Test
    @DisplayName("LLM 引擎失败时降级回静态词，绝不阻断业务")
    void llmFallbackToStatic() {
        AiProperties props = new AiProperties();
        props.setSensitiveWords(List.of("代考"));
        ModelRouter router = mock(ModelRouter.class);
        when(router.chat(anyString(), anyString())).thenThrow(
                new ModelRouter.LlmException(null, true, "Ollama 未启动"));
        ModerateLogRepository repo = mock(ModerateLogRepository.class);
        doNothing().when(repo).save(anyLong(), any(), any(), any(), any(), any(), any());
        ModerationService svc = new ModerationService(props, router, new PromptBuilder(props), repo, new ObjectMapper());

        Map<String, Object> r = svc.moderate(1L, "代考", "NOTICE", "LLM");
        assertEquals("MEDIUM", r.get("riskLevel"));
        assertEquals("STATIC_WORDS", r.get("engine"));
        assertFalse(((List<?>) r.get("hitWords")).isEmpty());
    }
}
