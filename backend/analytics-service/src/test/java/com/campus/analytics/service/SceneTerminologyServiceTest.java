package com.campus.analytics.service;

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
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 术语表与指标展示名（第九轮候选10 服务3）。
 *
 * <p>三件事必须钉住：命中配置用配置名；配置是好的但缺这个键用原键（不编造）；
 * 配置整体不可用时同样用原键但要标降级。第三种与前两种的区别是
 * 「配置没接上」还是「配置就是这样」，合并成一个布尔值就分不清了。
 */
class SceneTerminologyServiceTest {

    private static final String BODY = """
            {"code":0,"msg":"ok","data":{
              "sceneId":"campus","version":"1.0.0","degraded":false,"degradeReason":null,
              "metrics":[{"key":"studyScore","label":"学业分","kind":"weighted","weight":0.4,
                          "derived":false,"inputs":[]}],
              "rules":[],
              "terminology":{"student":"学生","dept":"院系","courier":"接单员"}
            }}
            """;

    private HttpServer server;
    private final AtomicInteger hitCount = new AtomicInteger();
    private final AtomicReference<String> body = new AtomicReference<>(BODY);
    private final AtomicReference<Integer> status = new AtomicReference<>(200);

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private SceneTerminologyService service(String baseUrl, long cacheMillis) {
        SceneConfigFetcher fetcher = new SceneConfigFetcher(baseUrl, "metrics,terminology", new ObjectMapper(),
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(300)).build(),
                Duration.ofMillis(800), cacheMillis);
        return new SceneTerminologyService(fetcher);
    }

    private String startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(SceneConfigFetcher.PATH_MODEL, exchange -> {
            hitCount.incrementAndGet();
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    @DisplayName("术语命中：用场景配置的中文名，标 source=scene")
    void termFromScene() throws Exception {
        SceneTerminologyService s = service(startServer(), 60_000L);

        SceneTerminologyService.Term t = s.term("student");

        assertEquals("学生", t.label());
        assertEquals("student", t.key());
        assertEquals(SceneTerminologyService.SOURCE_SCENE, t.source());
        assertFalse(t.degraded());
    }

    @Test
    @DisplayName("术语缺键：用原 key，不编造名字，且不标降级")
    void missingTermFallsBackToKey() throws Exception {
        SceneTerminologyService s = service(startServer(), 60_000L);

        SceneTerminologyService.Term t = s.term("geofence");

        assertEquals("geofence", t.label(), "缺键时显示原 key，不能猜一个中文名");
        assertEquals(SceneTerminologyService.SOURCE_KEY, t.source());
        assertFalse(t.degraded(), "配置本身是好的，只是没这个键");
    }

    @Test
    @DisplayName("指标展示名命中：studyScore → 学业分")
    void metricLabelFromScene() throws Exception {
        SceneTerminologyService s = service(startServer(), 60_000L);

        SceneTerminologyService.Term t = s.metricLabel("studyScore");

        assertEquals("学业分", t.label());
        assertEquals(SceneTerminologyService.SOURCE_SCENE, t.source());
    }

    @Test
    @DisplayName("指标键不同名时不猜：student-growth 查不到就返回原键")
    void metricLabelUnknownKeepsKey() throws Exception {
        SceneTerminologyService s = service(startServer(), 60_000L);

        SceneTerminologyService.Term t = s.metricLabel("student-growth");

        assertEquals("student-growth", t.label(),
                "接口路径键与场景 metrics[].key 不同名，猜出来的名字比原键更误导");
        assertEquals(SceneTerminologyService.SOURCE_KEY, t.source());
    }

    @Test
    @DisplayName("配置不可用：基线内的键仍有中文名，基线外的键用原键，都标降级")
    void configUnavailableDegrades() {
        SceneTerminologyService s = service("http://127.0.0.1:9", 60_000L);

        // 基线覆盖三个核心实体，降级时它们仍有名字——不是"所有术语都没了"
        SceneTerminologyService.Term base = s.term("student");
        assertEquals("学生", base.label(), "基线内的键在降级时仍应有中文名");
        assertTrue(base.degraded());
        assertFalse(base.stale(), "从未成功过不算「旧值」");
        assertTrue(base.degradeReason().contains("拉取失败"), base.degradeReason());

        // 基线外的键退回原 key，而不是空串——空白会让人以为接口坏了
        SceneTerminologyService.Term other = s.term("courier");
        assertEquals("courier", other.label());
        assertTrue(other.degraded());
    }

    @Test
    @DisplayName("先成功后失败：沿用上次成功的术语，不退回原键")
    void staleKeepsLastGoodTerminology() throws Exception {
        SceneTerminologyService s = service(startServer(), 0L);
        assertEquals("学生", s.term("student").label());

        status.set(500);
        SceneTerminologyService.Term after = s.term("student");

        assertEquals("学生", after.label(), "刷新失败时最该保住的是上一次的口径");
        assertTrue(after.degraded());
        assertTrue(after.stale(), "必须区分「用的是旧值」而不是「没有值」");
        assertTrue(after.degradeReason().contains("沿用上次成功配置"), after.degradeReason());
    }

    @Test
    @DisplayName("缓存期内不重复请求上游")
    void cacheAvoidsRepeatedFetch() throws Exception {
        SceneTerminologyService s = service(startServer(), 60_000L);
        s.term("student");
        s.term("dept");
        assertEquals(1, hitCount.get());
    }
}
