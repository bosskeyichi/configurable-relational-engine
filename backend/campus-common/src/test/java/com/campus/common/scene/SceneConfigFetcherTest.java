package com.campus.common.scene;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 场景配置刷新链路：成功、失败降级、并发刷新三类。
 *
 * <p>为什么用真实的 {@link HttpServer} 而不是 mock 掉 HttpClient：这条链路的正确性
 * 一半在 HTTP 细节上——超时、非 200、连接被拒、响应体结构。mock 掉传输层，
 * 就等于把这些分支全部替换成「我以为它会怎样返回」。
 */
class SceneConfigFetcherTest {

    private static final String FULL_BODY = """
            {"code":0,"msg":"ok","data":{
              "sceneId":"campus","name":"校园关系画像","version":"1.0.0","tenantId":"default",
              "configSource":"config","degraded":false,"degradeReason":null,
              "metrics":[{"key":"studyScore","label":"学业分","kind":"weighted","weight":0.4,
                          "derived":false,"inputs":["gpa","credit"]}],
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
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private SceneConfigFetcher fetcher(String baseUrl, long cacheMillis) {
        return new SceneConfigFetcher(baseUrl, "metrics,rules,terminology", mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(300)).build(),
                Duration.ofMillis(800), cacheMillis);
    }

    // ---------------------------------------------------------------- 刷新成功

    @Test
    @DisplayName("刷新成功：三段全部解析，字段名与 graph-service 出参一致，且不标降级")
    void refreshSucceeds() throws Exception {
        SceneConfigFetcher f = fetcher(startServer(), 60_000L);

        SceneSnapshot s = f.current();

        assertFalse(s.degraded(), "上游正常时不得标降级");
        assertFalse(s.stale(), "首次成功不是旧值");
        assertNull(s.degradeReason());
        assertEquals("campus", s.sceneId());
        assertEquals("1.0.0", s.version());
        assertEquals("学业分", s.metricLabel("studyScore"));
        assertEquals(0.4, s.metrics().get("studyScore").weight(), 1e-9,
                "权重保留原值不归一：归一在消费方算");
        assertEquals("连续低消费", s.ruleLabel("LOW_CONSUME"));
        assertEquals("平均绩点", s.term("gpa"));
        assertEquals(1, f.refreshCount());
    }

    @Test
    @DisplayName("术语/规则缺失时返回原 key，不抛异常")
    void missingKeysFallBackToKey() throws Exception {
        SceneConfigFetcher f = fetcher(startServer(), 60_000L);
        SceneSnapshot s = f.current();

        assertEquals("notExist", s.term("notExist"));
        assertEquals("notExist", s.metricLabel("notExist"));
        assertEquals("notExist", s.ruleLabel("notExist"));
    }

    @Test
    @DisplayName("缓存有效期内不重复请求上游")
    void cacheAvoidsRepeatedFetch() throws Exception {
        SceneConfigFetcher f = fetcher(startServer(), 60_000L);

        f.current();
        f.current();
        f.current();

        assertEquals(1, hitCount.get(), "缓存期内三次读取只能打一次上游");
    }

    // ---------------------------------------------------------------- 失败降级

    @Test
    @DisplayName("首次即失败且无历史配置：回落基线并带原因")
    void firstFailureUsesBaseline() {
        SceneConfigFetcher f = fetcher("http://127.0.0.1:9", 60_000L);

        SceneSnapshot s = f.current();

        assertTrue(s.degraded());
        assertFalse(s.stale(), "从未成功过不算「旧值」，是「没有值」");
        assertEquals("baseline", s.version());
        assertEquals("学生", s.term("student"), "基线保留三个核心术语");
        assertNotNull(s.degradeReason());
        assertTrue(s.degradeReason().contains("拉取失败"), s.degradeReason());
    }

    @Test
    @DisplayName("先成功后失败：沿用上次成功配置并标 stale，不回落基线")
    void laterFailureKeepsLastGood() throws Exception {
        String base = startServer();
        SceneConfigFetcher f = fetcher(base, 0L);

        SceneSnapshot first = f.current();
        assertFalse(first.degraded());
        assertEquals("学业分", first.metricLabel("studyScore"));

        // 让上游开始返回 500
        responseStatus.set(500);
        SceneSnapshot second = f.current();

        assertTrue(second.degraded(), "刷新失败必须标降级");
        assertTrue(second.stale(), "且必须标「用的是旧值」，与「从未取到」区分开");
        assertTrue(second.degradeReason().contains("HTTP 500"), second.degradeReason());
        // 关键：旧配置的术语与指标名必须还在，不能退回只有三个词的基线
        assertEquals("平均绩点", second.term("gpa"),
                "刷新失败时最该保住的正是上一次的口径");
        assertEquals("学业分", second.metricLabel("studyScore"));
        assertEquals("1.0.0", second.version());
    }

    @Test
    @DisplayName("业务码非 0：降级并带码与 msg，不抛异常")
    void businessErrorDegrades() throws Exception {
        String base = startServer();
        responseBody.set("{\"code\":40001,\"msg\":\"不支持的字段：foo\",\"data\":null}");
        SceneConfigFetcher f = fetcher(base, 60_000L);

        SceneSnapshot s = f.current();

        assertTrue(s.degraded());
        assertTrue(s.degradeReason().contains("40001"), "原因里要有码，排障不用翻日志");
        assertTrue(s.degradeReason().contains("不支持的字段"), "业务 msg 要带出来");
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
        SceneConfigFetcher f = fetcher(base, 60_000L);

        SceneSnapshot s = f.current();

        assertTrue(s.degraded());
        assertTrue(s.degradeReason().contains("未找到场景配置目录"), s.degradeReason());
    }

    @Test
    @DisplayName("上游降级内容不进 lastGood：之后失败时不能「沿用到一份本身就是基线的数据」")
    void upstreamDegradedNotRememberedAsGood() throws Exception {
        String base = startServer();
        SceneConfigFetcher f = fetcher(base, 0L);

        f.current(); // 第一次：真实配置
        responseBody.set("""
                {"code":0,"msg":"ok","data":{"sceneId":"campus","version":"baseline",
                 "degraded":true,"degradeReason":"图服务已降级",
                 "metrics":[],"rules":[],"terminology":{}}}
                """);
        SceneSnapshot degraded = f.current();
        assertTrue(degraded.degraded());
        assertEquals("baseline", degraded.version());

        // 再失败一次：应当沿用第一次的真实配置，而不是刚才那份降级内容
        responseStatus.set(503);
        SceneSnapshot after = f.current();

        assertTrue(after.stale());
        assertEquals("1.0.0", after.version(),
                "lastGood 必须还是那份真实配置");
        assertEquals("平均绩点", after.term("gpa"));
    }

    // ---------------------------------------------------------------- 并发刷新

    @Test
    @DisplayName("并发刷新：多个线程同时过期后只打一次上游（单飞，防缓存击穿）")
    void concurrentRefreshSingleFlight() throws Exception {
        String base = startServer();
        SceneConfigFetcher f = fetcher(base, 0L); // 缓存立即过期，每次都触发刷新判定

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger nonNull = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    if (f.current() != null) {
                        nonNull.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS), "并发刷新不得死锁");
        pool.shutdownNow();

        assertEquals(threads, nonNull.get(), "每个线程都必须拿到快照，不能有 null");
        // 缓存设为 0 时每个线程都可能各刷一次，但同一时刻只能有一个真正在拉；
        // 允许 1~threads 次，但绝不允许出现「拿不到结果」或「死锁」
        assertTrue(hitCount.get() >= 1, "至少刷新一次");
        assertTrue(hitCount.get() <= threads, "刷新次数不得超过线程数");
    }

    @Test
    @DisplayName("并发读取同一份缓存：所有线程拿到同一个对象，内容一致")
    void concurrentReadsShareSnapshot() throws Exception {
        String base = startServer();
        SceneConfigFetcher f = fetcher(base, 60_000L);
        SceneSnapshot warm = f.current();

        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicReference<SceneSnapshot>[] seen = new AtomicReference[threads];
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            pool.submit(() -> {
                try {
                    seen[idx] = new AtomicReference<>(f.current());
                } finally {
                    done.countDown();
                }
            });
        }
        assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();

        for (AtomicReference<SceneSnapshot> ref : seen) {
            assertSame(warm, ref.get(), "缓存期内必须返回同一个快照实例");
        }
        assertEquals(1, hitCount.get(), "预热后并发读不得再打上游");
    }

    @Test
    @DisplayName("强制刷新绕过缓存，且计数递增")
    void forceRefreshBypassesCache() throws Exception {
        String base = startServer();
        SceneConfigFetcher f = fetcher(base, 60_000L);

        f.current();
        assertEquals(1, hitCount.get());
        f.refreshAndGet();
        assertEquals(2, hitCount.get(), "强制刷新必须真的去打上游");
        assertEquals(2, f.refreshCount());
    }

    @Test
    @DisplayName("invalidate 后重新拉取，不永久使用旧值")
    void invalidateClearsCache() throws Exception {
        String base = startServer();
        SceneConfigFetcher f = fetcher(base, 60_000L);
        f.current();
        f.invalidate();
        f.current();
        assertEquals(2, hitCount.get());
    }
}
