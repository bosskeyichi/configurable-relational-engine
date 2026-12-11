package com.campus.ai.llm;

import com.campus.ai.config.AiProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 本地 Ollama 客户端（<b>只连本地，禁止外部 API —— ADR-03</b>）。
 *
 * <p>使用 JDK 自带 {@link HttpClient}，不引入额外 SDK，避免版本漂移；
 * 请求 {@code POST {baseUrl}/api/chat}（Ollama 原生对话接口，支持 system/user 分离）。</p>
 *
 * <p>安全：用户问句只作为 {@code user} 消息，绝不拼进 system prompt（防提示词注入，架构 §9.3）。</p>
 */
@Component
public class OllamaClient {

    private static final Logger log = LoggerFactory.getLogger(OllamaClient.class);

    private final AiProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public OllamaClient(AiProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    /**
     * 单轮对话推理。
     *
     * @param model      模型名（qwen2.5:7b-instruct-q4_K_M 等）
     * @param systemPrompt 系统提示词（由我方构造，不含用户输入）
     * @param userMessage  用户消息
     * @param timeout      超时
     * @return 模型输出文本
     * @throws ModelUnavailableException Ollama 不可达或返回非 200
     * @throws ModelTimeoutException     超过 timeout
     */
    public String chat(String model, String systemPrompt, String userMessage, Duration timeout) {
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("model", model);
            body.put("stream", false);
            ObjectNode options = body.putObject("options");
            options.put("temperature", 0.3);
            options.put("num_ctx", 4096);
            var messages = body.putArray("messages");
            if (systemPrompt != null && !systemPrompt.isBlank()) {
                ObjectNode sys = messages.addObject();
                sys.put("role", "system");
                sys.put("content", systemPrompt);
            }
            ObjectNode user = messages.addObject();
            user.put("role", "user");
            user.put("content", userMessage);

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(props.getBaseUrl() + "/api/chat"))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();

            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                throw new ModelUnavailableException("Ollama 返回 HTTP " + resp.statusCode());
            }
            JsonNode root = mapper.readTree(resp.body());
            String content = root.path("message").path("content").asText("");
            if (content.isBlank()) {
                throw new ModelUnavailableException("Ollama 返回空内容");
            }
            return content;
        } catch (ModelUnavailableException | ModelTimeoutException e) {
            throw e;
        } catch (java.net.http.HttpTimeoutException e) {
            throw new ModelTimeoutException("推理超时: " + e.getMessage());
        } catch (java.net.ConnectException e) {
            throw new ModelUnavailableException("Ollama 未启动或地址不可达: " + props.getBaseUrl());
        } catch (Exception e) {
            throw new ModelUnavailableException("Ollama 调用失败: " + e.getMessage());
        }
    }

    /** 健康检查：GET /api/tags（ADR-03：每 60s 一次）。 */
    public boolean healthy() {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(props.getBaseUrl() + "/api/tags"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() == 200;
        } catch (Exception e) {
            log.debug("Ollama 健康检查失败: {}", e.getMessage());
            return false;
        }
    }

    /** 模型不可用（60001）。 */
    public static class ModelUnavailableException extends RuntimeException {
        public ModelUnavailableException(String message) {
            super(message);
        }
    }

    /** 推理超时（60003）。 */
    public static class ModelTimeoutException extends RuntimeException {
        public ModelTimeoutException(String message) {
            super(message);
        }
    }
}
