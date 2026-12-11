package com.campus.realtime.service;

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 预警规则名的场景口径（第九轮候选10 服务2）。
 *
 * <p>要钉住三件事：
 * <ul>
 *   <li>配置里有这条规则 → 用配置的 label，并标 {@code source=scene}；</li>
 *   <li>配置里没有 → 回退数据库名，标 {@code source=db}，不抛异常；</li>
 *   <li>配置整体不可用 → 同样回退数据库名，但必须标 {@code degraded} 并带原因。</li>
 * </ul>
 * 第三点与前两点的区别是「配置没接上」还是「配置就是这样」，合并成一个布尔值就分不清了。
 */
class SceneRuleLabelServiceTest {

    private static final String BODY = """
            {"code":0,"msg":"ok","data":{
              "sceneId":"campus","version":"1.0.0","degraded":false,"degradeReason":null,
              "metrics":[],
              "rules":[
                {"key":"LOW_CONSUME","label":"连续低消费","severity":"medium"},
                {"key":"BORROW_STALL","label":"借阅停滞","severity":"low"}
              ],
              "terminology":{}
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

    private SceneRuleLabelService service(String baseUrl, long cacheMillis) {
        SceneConfigFetcher fetcher = new SceneConfigFetcher(baseUrl, "rules", new ObjectMapper(),
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(300)).build(),
                Duration.ofMillis(800), cacheMillis);
        return new SceneRuleLabelService(fetcher);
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
    @DisplayName("配置里有这条规则：用配置 label 与 severity，标 source=scene")
    void labelFromScene() throws Exception {
        SceneRuleLabelService s = service(startServer(), 60_000L);

        SceneRuleLabelService.RuleLabel l = s.label("LOW_CONSUME", "数据库里的名字");

        assertEquals("连续低消费", l.name());
        assertEquals("medium", l.severity());
        assertEquals(SceneRuleLabelService.SOURCE_SCENE, l.source());
        assertFalse(l.degraded());
        assertNull(l.degradeReason());
    }

    @Test
    @DisplayName("配置里没有这条规则：回退数据库名，标 source=db，且不标降级")
    void missingRuleFallsBackToDb() throws Exception {
        SceneRuleLabelService s = service(startServer(), 60_000L);

        SceneRuleLabelService.RuleLabel l = s.label("SOME_OTHER_RULE", "数据库里的名字");

        assertEquals("数据库里的名字", l.name());
        assertNull(l.severity(), "配置里没有这条规则时不该编一个严重度出来");
        assertEquals(SceneRuleLabelService.SOURCE_DB, l.source());
        assertFalse(l.degraded(), "配置本身是好的，只是没这条规则");
    }

    @Test
    @DisplayName("配置整体不可用：回退数据库名并标降级，带原因")
    void configUnavailableDegrades() {
        SceneRuleLabelService s = service("http://127.0.0.1:9", 60_000L);

        SceneRuleLabelService.RuleLabel l = s.label("LOW_CONSUME", "连续3天低消费");

        assertEquals("连续3天低消费", l.name(), "降级时必须有名字可用，不能空着");
        assertEquals(SceneRuleLabelService.SOURCE_DB, l.source());
        assertTrue(l.degraded());
        assertFalse(l.stale(), "从未成功过不算「旧值」，是「没有值」");
        assertTrue(l.degradeReason().contains("拉取失败"), l.degradeReason());
    }

    @Test
    @DisplayName("先成功后失败：沿用上次成功的规则名（与 ai-service 同一条刷新链路）")
    void staleKeepsLastGoodLabels() throws Exception {
        SceneRuleLabelService s = service(startServer(), 0L);
        assertEquals("连续低消费", s.label("LOW_CONSUME", "db名").name());

        status.set(500);
        SceneRuleLabelService.RuleLabel after = s.label("LOW_CONSUME", "db名");

        assertEquals("连续低消费", after.name(),
                "刷新失败时最该保住的是上一次的口径，不是退回数据库名");
        assertEquals(SceneRuleLabelService.SOURCE_SCENE, after.source());
        assertTrue(after.degraded(), "但仍要标降级，让调用方知道可能过期");
        assertTrue(after.stale(), "且必须区分「用的是旧值」而不是「没有值」");
        assertTrue(after.degradeReason().contains("沿用上次成功配置"), after.degradeReason());
        assertTrue(after.degradeReason().contains("HTTP 500"), "原始失败原因不能被丢掉：" + after.degradeReason());
    }

    @Test
    @DisplayName("库规则码与场景 key 不同名时走别名：LOW_CONSUME_3D → LOW_CONSUME")
    void libraryRuleCodeMapsToSceneKey() throws Exception {
        SceneRuleLabelService s = service(startServer(), 60_000L);

        // 端到端冒烟发现的真实不一致：场景配置是 LOW_CONSUME，库里是 LOW_CONSUME_3D。
        // 不做映射的话规则名永远查不到、永远回退数据库名，接入了等于没接。
        SceneRuleLabelService.RuleLabel l = s.label("LOW_CONSUME_3D", "数据库里的名字");

        assertEquals("连续低消费", l.name(), "必须通过别名命中场景配置");
        assertEquals(SceneRuleLabelService.SOURCE_SCENE, l.source());
        assertEquals("medium", l.severity());
    }

    @Test
    @DisplayName("没有别名的规则码按同名查找，查不到再回退数据库名")
    void unknownRuleStillFallsBack() throws Exception {
        SceneRuleLabelService s = service(startServer(), 60_000L);

        SceneRuleLabelService.RuleLabel l = s.label("SOME_NEW_RULE", "数据库里的名字");

        assertEquals("数据库里的名字", l.name());
        assertEquals(SceneRuleLabelService.SOURCE_DB, l.source());
    }

    @Test
    @DisplayName("缓存期内不重复请求上游")
    void cacheAvoidsRepeatedFetch() throws Exception {
        SceneRuleLabelService s = service(startServer(), 60_000L);
        s.label("LOW_CONSUME", "x");
        s.label("BORROW_STALL", "y");
        assertEquals(1, hitCount.get());
    }

    @Test
    @DisplayName("失败计数可见，降级不是静默行为")
    void failureCountVisible() {
        SceneRuleLabelService s = service("http://127.0.0.1:9", 60_000L);
        s.label("LOW_CONSUME", "x");
        assertEquals(1, s.failureCount());
    }
}
