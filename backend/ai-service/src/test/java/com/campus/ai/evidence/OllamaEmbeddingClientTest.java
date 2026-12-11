package com.campus.ai.evidence;

import com.campus.ai.config.AiProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ollama embedding 客户端（§104 E2-4）。
 *
 * <p>本用件不起真实 Ollama：走的是不可达地址的快失败路径，验的是"失败怎么表现"。
 * 真实调用由 qa 在有模型的机器上另行实测——用测试假装连上了 Ollama，只会得到一份看起来过的报告。
 */
class OllamaEmbeddingClientTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private OllamaEmbeddingClient client(String baseUrl) {
        AiProperties p = new AiProperties();
        p.setBaseUrl(baseUrl);
        return new OllamaEmbeddingClient(p, mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(200)).build(),
                Duration.ofMillis(200), OllamaEmbeddingClient.DEFAULT_MODEL);
    }

    @Test
    @DisplayName("空文本拒绝：空文本没有语义，算出的向量不代表任何东西")
    void rejectsBlankText() {
        OllamaEmbeddingClient c = client("http://127.0.0.1:9");
        assertThrows(IllegalArgumentException.class, () -> c.embed(""));
        assertThrows(IllegalArgumentException.class, () -> c.embed("   "));
    }

    @Test
    @DisplayName("连不上时抛 EmbeddingUnavailable，不返回空向量")
    void throwsWhenUnreachable() {
        OllamaEmbeddingClient c = client("http://127.0.0.1:9");
        OllamaEmbeddingClient.EmbeddingUnavailableException e =
                assertThrows(OllamaEmbeddingClient.EmbeddingUnavailableException.class,
                        () -> c.embed("学生对机器学习感兴趣"));
        assertTrue(e.getMessage() != null && !e.getMessage().isBlank(), "失败必须带原因");
    }

    @Test
    @DisplayName("批量空输入返回空列表；任一条失败整体失败（不许部分成功）")
    void batchFailsAsWhole() {
        OllamaEmbeddingClient c = client("http://127.0.0.1:9");
        assertEquals(List.of(), c.embedBatch(List.of()));
        assertThrows(OllamaEmbeddingClient.EmbeddingUnavailableException.class,
                () -> c.embedBatch(List.of("a", "b")));
    }

    @Test
    @DisplayName("模型不可达时 available()=false，不抛异常（健康检查不能把服务带崩）")
    void availableIsFalseWhenDown() {
        OllamaEmbeddingClient c = client("http://127.0.0.1:9");
        assertTrue(!c.available());
    }

    @Test
    @DisplayName("连接被拒时失败信息必须可读：不能是「嵌入调用失败: null」")
    void failureReasonIsReadable() {
        OllamaEmbeddingClient c = client("http://127.0.0.1:9");
        OllamaEmbeddingClient.EmbeddingUnavailableException e =
                assertThrows(OllamaEmbeddingClient.EmbeddingUnavailableException.class,
                        () -> c.embed("学生对机器学习感兴趣"));

        // 真实实测过的问题：ConnectException.getMessage() 可能为 null，
        // 只拼 getMessage() 会得到"...: null"，现场无法定位。
        assertNotNull(e.getMessage());
        assertFalse(e.getMessage().contains("null"), "失败原因里不能出现 null，实际: " + e.getMessage());
        assertTrue(e.getMessage().contains("ConnectException")
                        || e.getMessage().contains("connect")
                        || e.getMessage().contains("Connection"),
                "失败原因要能看出是连接问题，实际: " + e.getMessage());
    }

    @Test
    @DisplayName("describe：message 为 null 时退回异常类型名，不返回 null 字面量")
    void describeHandlesNullMessage() {
        assertEquals("java.lang.IllegalStateException",
                OllamaEmbeddingClient.describe(new IllegalStateException()));
        assertEquals("IllegalStateException: boom",
                OllamaEmbeddingClient.describe(new IllegalStateException("boom")));
        assertEquals("未知错误", OllamaEmbeddingClient.describe(null));
    }

    @Test
    @DisplayName("默认模型名是本机实测存在的 tag")
    void defaultModelIsRealTag() {
        assertEquals("qwen3-embedding:0.6b", OllamaEmbeddingClient.DEFAULT_MODEL);
        assertEquals(1024, OllamaEmbeddingClient.DEFAULT_DIMENSION, "本机实测维度 1024");
    }
}
