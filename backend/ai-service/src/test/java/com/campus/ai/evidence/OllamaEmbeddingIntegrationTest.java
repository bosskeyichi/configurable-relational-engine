package com.campus.ai.evidence;

import com.campus.ai.config.AiProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 Ollama 嵌入集成测试（§104 E2-4）。
 *
 * <p>默认跳过；显式开启：
 * {@code OLLAMA_INTEGRATION_URL=http://127.0.0.1:11434 mvn -o -pl ai-service test -Dtest=OllamaEmbeddingIntegrationTest}
 *
 * <p>它验的是桩测不到的两件事：真实模型输出的维数是否与 DDL 一致（1024），
 * 以及不同语义的文本是否真的产生不同向量——后者如果为假，向量召回等于随机。
 */
class OllamaEmbeddingIntegrationTest {

    private static String baseUrl() {
        String v = System.getenv("OLLAMA_INTEGRATION_URL");
        return v == null || v.isBlank() ? null : v;
    }

    private static OllamaEmbeddingClient client(String base) {
        AiProperties props = new AiProperties();
        props.setBaseUrl(base);
        return new OllamaEmbeddingClient(props, new ObjectMapper(),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
                Duration.ofSeconds(40), OllamaEmbeddingClient.DEFAULT_MODEL);
    }

    @Test
    @DisplayName("真实模型：输出 1024 维，与 DDL vector(1024) 一致")
    void producesRealDimension() {
        String base = baseUrl();
        org.junit.jupiter.api.Assumptions.assumeTrue(base != null,
                "未提供 OLLAMA_INTEGRATION_URL，跳过真实嵌入用例");

        OllamaEmbeddingClient c = client(base);
        assertTrue(c.available(), "模型 " + OllamaEmbeddingClient.DEFAULT_MODEL + " 必须已注册");

        double[] vec = c.embed("学生对机器学习与算法竞赛感兴趣");

        assertEquals(1024, vec.length, "实测维数必须与建表 vector(1024) 一致，否则真实写入必然报错");
        double norm = 0;
        for (double v : vec) {
            norm += v * v;
        }
        assertTrue(norm > 0, "向量不能是零向量（零向量入库会被拒绝，召回也永远漏这条）");
    }

    @Test
    @DisplayName("真实模型：语义不同的文本产生不同向量（否则向量召回等于随机）")
    void differentTextMeansDifferentVector() {
        String base = baseUrl();
        org.junit.jupiter.api.Assumptions.assumeTrue(base != null,
                "未提供 OLLAMA_INTEGRATION_URL，跳过真实嵌入用例");

        OllamaEmbeddingClient c = client(base);
        double[] a = c.embed("学生对机器学习与算法竞赛感兴趣");
        double[] b = c.embed("学生喜欢食堂新菜品与周末聚餐");

        assertNotEquals(a[0], b[0], "两段无关文本的首分量不应完全相同");
        // 余弦相似度应明显低于同义文本之间（0.99 级别），这里给一个宽松上界说明确实区分开了。
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        double cos = dot / (Math.sqrt(na) * Math.sqrt(nb));
        assertTrue(cos < 0.95, "无关文本的余弦相似度应明显小于 1，实测 " + cos);
    }
}
