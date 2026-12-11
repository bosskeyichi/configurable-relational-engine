package com.campus.ai.controller;

import com.campus.ai.common.ApiResponse;
import com.campus.ai.config.AiProperties;
import com.campus.ai.llm.ModelRouter;
import com.campus.ai.scene.SceneVocabulary;
import com.campus.ai.scene.SceneVocabularyClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * §6.5 模型状态 {@code GET /api/ai/status}（ADMIN）。
 *
 * <p>输出与 API 契约一致：primary / fallback / primaryHealthy / activeModel / concurrencyLimit / queueSize，
 * 另加 {@code externalApiAllowed=false} 作为「禁止外部 API」的自证（ADR-03）。</p>
 */
@RestController
@RequestMapping("/api/ai")
public class ModelStatusController {

    private final AiProperties props;
    private final ModelRouter router;
    private final SceneVocabularyClient vocabularyClient;

    public ModelStatusController(AiProperties props, ModelRouter router,
                                 SceneVocabularyClient vocabularyClient) {
        this.props = props;
        this.router = router;
        this.vocabularyClient = vocabularyClient;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        boolean healthy = router.isPrimaryHealthy();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("primary", props.getPrimaryModel());
        data.put("fallback", props.getFallbackModel());
        data.put("primaryHealthy", healthy);
        data.put("activeModel", router.activeModel());
        data.put("concurrencyLimit", props.getConcurrencyLimit());
        data.put("queueSize", router.queueSize());
        data.put("baseUrl", props.getBaseUrl());
        data.put("externalApiAllowed", false);
        data.put("timeoutSeconds", props.getTimeoutSeconds());
        data.put("sqlWhitelistViews", props.getSqlWhitelistViews());
        data.put("sqlMaxRows", props.getSqlMaxRows());
        data.put("sqlTimeoutMs", props.getSqlTimeoutMs());
        // 场景口径状态：运维要能看见"这一轮用的术语表从哪来"，否则降级了也没人知道。
        // 只回规模与来源，不回内容——内容进提示词就够了，状态页不是配置浏览器。
        SceneVocabulary vocabulary = vocabularyClient.current();
        Map<String, Object> scene = new LinkedHashMap<>();
        scene.put("sceneId", vocabulary.sceneId());
        scene.put("version", vocabulary.version());
        scene.put("degraded", vocabulary.degraded());
        scene.put("degradeReason", vocabulary.degradeReason());
        scene.put("metricCount", vocabulary.metrics().size());
        scene.put("ruleCount", vocabulary.rules().size());
        scene.put("terminologyCount", vocabulary.terminology().size());
        data.put("sceneVocabulary", scene);
        return ApiResponse.ok(data);
    }
}
