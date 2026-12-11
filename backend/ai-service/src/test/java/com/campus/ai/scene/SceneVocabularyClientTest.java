package com.campus.ai.scene;

import com.campus.ai.config.AiProperties;
import com.campus.common.scene.SceneConfigFetcher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ai-service 的场景词汇表：共享刷新链路 → 提示词口径的映射。
 *
 * <p>本次（第九轮候选10）把拉取/解析/缓存/降级/并发从本服务搬到 campus-common，
 * 本类验证两件事：
 * <ul>
 *   <li><b>映射正确</b>——共享快照的三段要原样进 {@link SceneVocabulary}，权重不归一；</li>
 *   <li><b>降级语义</b>——上游失败时本服务不能不可用；首次失败回落基线，
 *       成功过之后失败则<b>沿用旧配置</b>并标降级，这是与改造前最大的行为差异。</li>
 * </ul>
 *
 * <p>用真实 {@link HttpServer} 而不是 mock 传输层：这条链路的正确性一半在 HTTP 细节上
 * （超时、非 200、连接被拒、响应体结构），mock 掉等于把这些分支换成「我以为它会怎样返回」。
 */
class SceneVocabularyClientTest {

    private static final String FULL_BODY = """
            {"code":0,"msg":"ok","data":{
              "sceneId":"campus","name":"校园关系画像","version":"1.0.0","tenantId":"default",
              "configSource":"config","degraded":false,"degradeReason":null,
              "metrics":[
                {"key":"studyScore","label":"学业分","kind":"weighted","weight":0.4,
                 "derived":false,"inputs":["gpa","credit"]},
                {"key":"portraitScore","label":"综合画像分","kind":"expression","weight":0.0,
                 "derived":true,"inputs":["studyScore"]}
              ],
              "rules":[{"key":"LOW_CONSUME","label":"连续低消费","severity":"medium"}],
              "terminology":{"student":"学生","gpa":"平均绩点"}
            }}
            """;

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private final AtomicInteger hitCount = new AtomicInteger();
    private final AtomicReference<String> responseBody = new AtomicReference<>(FULL_BODY);
    private final AtomicReference<Integer> responseStatus = new AtomicReference<>(200);

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private String startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(SceneConfigFetcher.PATH_MODEL, exchange -> {
            hitCount.incrementAndGet();
            byte[] body = responseBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus.get(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private SceneVocabularyClient client(String baseUrl, long cacheMillis) {
        AiProperties p = new AiProperties();
        p.setGraphBaseUrl(baseUrl);
        SceneConfigFetcher fetcher = new SceneConfigFetcher(baseUrl, "metrics,rules,terminology", mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(300)).build(),
                Duration.ofMillis(800), cacheMillis);
        return new SceneVocabularyClient(p, fetcher);
    }

    // ---------------------------------------------------------------- 映射

    @Test
    @DisplayName("正常返回：三段全部映射，权重保留原值不归一")
    void mapsFullPayload() throws Exception {
        SceneVocabularyClient c = client(startServer(), 60_000L);

        SceneVocabulary v = c.current();

        assertFalse(v.degraded(), "上游正常时不得标降级");
        assertNull(v.degradeReason());
        assertEquals("campus", v.sceneId());
        assertEquals("1.0.0", v.version());
        assertEquals(2, v.metrics().size());
        assertEquals("学业分", v.metrics().get("studyScore").label());
        // 权重保留原值不归一：归一在消费方算，这里改了会让两边对不上账
        assertEquals(0.4, v.metrics().get("studyScore").weight(), 1e-9);
        assertEquals(List.of("gpa", "credit"), v.metrics().get("studyScore").inputs());
        assertEquals("连续低消费", v.rules().get("LOW_CONSUME").label());
        assertEquals("medium", v.rules().get("LOW_CONSUME").severity());
        assertEquals("平均绩点", v.terminology().get("gpa"));
    }

    @Test
    @DisplayName("术语进提示词片段：键与中文名都要出现，否则模型看不到口径")
    void terminologyReachesPrompt() throws Exception {
        SceneVocabulary v = client(startServer(), 60_000L).current();

        String hint = v.terminologyHint();
        assertTrue(hint.contains("gpa") && hint.contains("平均绩点"), hint);
        assertTrue(v.ruleHint().contains("连续低消费"), v.ruleHint());
        assertTrue(v.metricHint().contains("学业分"), v.metricHint());
    }

    // ---------------------------------------------------------------- 降级

    @Test
    @DisplayName("首次失败且无历史配置：回落基线并带原因")
    void firstFailureUsesBaseline() {
        SceneVocabulary v = client("http://127.0.0.1:9", 60_000L).current();

        assertTrue(v.degraded());
        assertEquals("baseline", v.version());
        assertEquals("学生", v.terminology().get("student"), "基线保留三个核心术语");
        assertNotNull(v.degradeReason());
        assertTrue(v.degradeReason().contains("拉取失败"), v.degradeReason());
    }

    @Test
    @DisplayName("先成功后失败：沿用上次成功配置，不回落基线（改造前的行为是回落基线）")
    void laterFailureKeepsLastGood() throws Exception {
        SceneVocabularyClient c = client(startServer(), 0L);
        SceneVocabulary first = c.current();
        assertFalse(first.degraded());
        assertEquals("学业分", first.metrics().get("studyScore").label());

        responseStatus.set(500);
        SceneVocabulary second = c.current();

        assertTrue(second.degraded(), "刷新失败必须标降级，让调用方知道口径可能不准");
        assertTrue(second.degradeReason().contains("沿用上次成功配置"), second.degradeReason());
        // 关键：旧配置的术语与指标名必须还在
        assertEquals("平均绩点", second.terminology().get("gpa"),
                "刷新失败时最该保住的正是上一次的口径");
        assertEquals("学业分", second.metrics().get("studyScore").label());
        assertEquals("1.0.0", second.version());
    }

    @Test
    @DisplayName("业务码非 0：降级并带码与 msg，不抛异常")
    void businessErrorDegrades() throws Exception {
        String base = startServer();
        responseBody.set("{\"code\":40001,\"msg\":\"不支持的字段：foo\",\"data\":null}");

        SceneVocabulary v = client(base, 60_000L).current();

        assertTrue(v.degraded());
        assertTrue(v.degradeReason().contains("40001"), "原因里要有码，排障时不用再翻日志");
        assertTrue(v.degradeReason().contains("不支持的字段"), "业务 msg 要带出来");
    }

    @Test
    @DisplayName("上游自己已降级：本服务必须跟着标降级，否则两层降级叠成「看起来正常」")
    void upstreamDegradedPropagates() throws Exception {
        String base = startServer();
        responseBody.set("""
                {"code":0,"msg":"ok","data":{"sceneId":"campus","version":"baseline",
                 "degraded":true,"degradeReason":"未找到场景配置目录",
                 "metrics":[],"rules":[],"terminology":{"student":"学生"}}}
                """);

        SceneVocabulary v = client(base, 60_000L).current();

        assertTrue(v.degraded());
        assertTrue(v.degradeReason().contains("未找到场景配置目录"), v.degradeReason());
    }

    @Test
    @DisplayName("字段缺失不炸：空 key 条目跳过，inputs 缺失给空列表")
    void toleratesMissingFields() throws Exception {
        String base = startServer();
        responseBody.set("""
                {"code":0,"msg":"ok","data":{
                  "sceneId":"campus","name":"campus","version":"1.0.0","degraded":false,
                  "metrics":[{"key":"","label":"空key"},{"key":"gpa","label":"平均绩点"}],
                  "rules":[],"terminology":{}
                }}
                """);

        SceneVocabulary v = client(base, 60_000L).current();

        assertEquals(1, v.metrics().size(), "空 key 的条目必须跳过，否则会污染按 key 的查表");
        assertTrue(v.metrics().get("gpa").inputs().isEmpty());
        assertTrue(v.rules().isEmpty());
    }

    // ---------------------------------------------------------------- 缓存

    @Test
    @DisplayName("缓存有效期内不重复请求上游")
    void cacheAvoidsRepeatedFetch() throws Exception {
        SceneVocabularyClient c = client(startServer(), 60_000L);
        c.current();
        c.current();
        assertEquals(1, hitCount.get());
    }

    @Test
    @DisplayName("强制刷新绕过缓存")
    void forceRefreshBypassesCache() throws Exception {
        SceneVocabularyClient c = client(startServer(), 60_000L);
        c.current();
        c.refresh();
        assertEquals(2, hitCount.get());
        assertEquals(2, c.refreshCount());
    }

    @Test
    @DisplayName("失败计数可见：降级不是静默行为，监控要能取到")
    void failureCountVisible() {
        SceneVocabularyClient c = client("http://127.0.0.1:9", 60_000L);
        c.current();
        assertEquals(1, c.failureCount());
    }
}
