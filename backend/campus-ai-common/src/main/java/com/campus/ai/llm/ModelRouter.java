package com.campus.ai.llm;

import com.campus.ai.config.AiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 模型路由与降级（ADR-03 项目负责人确认 Q-C 的全部落点）。
 *
 * <ol>
 *   <li><b>主模型</b> {@code qwen2.5:7b-instruct-q4_K_M}，<b>失败/超时 30s 自动降级</b> {@code qwen2.5:3b-instruct-q4_K_M}；</li>
 *   <li><b>禁止外部 API</b>：只认 {@code campus.ai.base-url} 指向的本地 Ollama；</li>
 *   <li><b>健康检查</b>：每 60s {@code GET /api/tags}，不可用直接走降级模型；</li>
 *   <li><b>并发闸门</b>：{@link Semaphore} 限 2（8G 显存安全并发），排队上限 10，超限 60001。</li>
 * </ol>
 *
 * <p>降级后仍失败 → 抛 {@link com.campus.ai.common.BizException}（60003），接口层统一转响应体。</p>
 */
@Component
public class ModelRouter {

    private static final Logger log = LoggerFactory.getLogger(ModelRouter.class);

    private final AiProperties props;
    private final OllamaClient client;
    private final Semaphore gate;
    private final AtomicInteger queueSize = new AtomicInteger(0);
    private final AtomicBoolean primaryHealthy = new AtomicBoolean(false);

    public ModelRouter(AiProperties props, OllamaClient client) {
        this.props = props;
        this.client = client;
        this.gate = new Semaphore(Math.max(1, props.getConcurrencyLimit()), true);
    }

    /** 每 60s 健康检查（ADR-03）。 */
    @Scheduled(fixedDelayString = "${campus.ai.health-check-seconds:60}000", initialDelay = 5000)
    public void healthCheck() {
        boolean ok = client.healthy();
        if (ok != primaryHealthy.get()) {
            log.info("Ollama 健康状态变更: {} -> {}", primaryHealthy.get(), ok);
        }
        primaryHealthy.set(ok);
    }

    /** 当前生效模型（primaryHealthy ? 主模型 : 备模型）。 */
    public String activeModel() {
        return primaryHealthy.get() ? props.getPrimaryModel() : props.getFallbackModel();
    }

    public boolean isPrimaryHealthy() {
        primaryHealthy.set(client.healthy());  // 主动刷新一次，供 /api/ai/status
        return primaryHealthy.get();
    }

    public int queueSize() {
        return queueSize.get();
    }

    /**
     * 推理入口：并发闸门 + 超时 + 降级。
     *
     * @throws LlmException 携带最终使用的模型与失败原因（由调用方转 60001/60003）
     */
    public LlmResult chat(String systemPrompt, String userMessage) {
        if (queueSize.get() >= props.getQueueLimit()) {
            throw new LlmException(null, true, "排队超限（上限 " + props.getQueueLimit() + "）");
        }
        queueSize.incrementAndGet();
        boolean acquired = false;
        try {
            acquired = gate.tryAcquire(props.getTimeoutSeconds() + 5L, TimeUnit.SECONDS);
            if (!acquired) {
                throw new LlmException(null, true, "等待推理槽位超时");
            }

            // 第一档：主模型（健康才尝试）
            if (primaryHealthy.get() && props.isFallbackEnabled()) {
                try {
                    String out = client.chat(props.getPrimaryModel(), systemPrompt, userMessage,
                            Duration.ofSeconds(props.getTimeoutSeconds()));
                    return new LlmResult(out, props.getPrimaryModel(), false);
                } catch (Exception e) {
                    log.warn("主模型失败，降级到备模型: {}", e.getMessage());
                    primaryHealthy.set(false);
                }
            }

            // 第二档：备模型（3B）
            try {
                String out = client.chat(props.getFallbackModel(), systemPrompt, userMessage,
                        Duration.ofSeconds(props.getTimeoutSeconds()));
                return new LlmResult(out, props.getFallbackModel(), true);
            } catch (OllamaClient.ModelTimeoutException te) {
                throw new LlmException(props.getFallbackModel(), false, "推理超时（主备均超时）：" + te.getMessage());
            } catch (Exception e) {
                throw new LlmException(props.getFallbackModel(), true, "模型不可用：" + e.getMessage());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException(null, true, "推理被中断");
        } finally {
            if (acquired) {
                gate.release();
            }
            queueSize.decrementAndGet();
        }
    }

    /** 推理结果（含实际使用的模型，供响应体 modelUsed 字段）。 */
    public static class LlmResult {
        private final String content;
        private final String model;
        private final boolean degraded;

        public LlmResult(String content, String model, boolean degraded) {
            this.content = content;
            this.model = model;
            this.degraded = degraded;
        }

        public String getContent() {
            return content;
        }

        public String getModel() {
            return model;
        }

        public boolean isDegraded() {
            return degraded;
        }
    }

    /** 推理失败（unavailable=true → 60001；false → 60003 超时）。 */
    public static class LlmException extends RuntimeException {
        private final String model;
        private final boolean unavailable;

        public LlmException(String model, boolean unavailable, String message) {
            super(message);
            this.model = model;
            this.unavailable = unavailable;
        }

        public String getModel() {
            return model;
        }

        public boolean isUnavailable() {
            return unavailable;
        }
    }
}
