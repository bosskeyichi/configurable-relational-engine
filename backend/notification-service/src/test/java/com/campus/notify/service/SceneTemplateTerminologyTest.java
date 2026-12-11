package com.campus.notify.service;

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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模板术语的场景口径。
 *
 * <p><b>本类的局限必须说清</b>：响应体是手写的，它符合 schema 但证明不了
 * 「campus.json 里真的有这一段」。t15 正是栽在这里——单测全绿而配置文件里
 * 根本没有 terminology 段，全部回退原 key。
 *
 * <p>因此本类只验「解析与降级逻辑对不对」，<b>真实取值</b>由
 * {@link #realCampusJsonHasTerminologyForTemplates()} 直接读配置文件验证，
 * 以及交付报告里的真实服务冒烟。
 */
class SceneTemplateTerminologyTest {

    private static final String BODY = """
            {"code":0,"msg":"ok","data":{
              "sceneId":"campus","version":"1.0.0","degraded":false,"degradeReason":null,
              "metrics":[],
              "rules":[],
              "terminology":{"warning":"预警","student":"学生","courier":"接单员"}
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

    private SceneTemplateTerminology client(String baseUrl, long cacheMillis) {
        SceneConfigFetcher fetcher = new SceneConfigFetcher(baseUrl, "terminology", new ObjectMapper(),
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(300)).build(),
                Duration.ofMillis(800), cacheMillis);
        return new SceneTemplateTerminology(fetcher);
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

    // ---------------------------------------------------------------- 别名映射

    @Test
    @DisplayName("模板 code 经别名映射到术语 key：WARNING_NOTIFY → warning + student")
    void aliasMapsTemplateCodeToTerms() throws Exception {
        SceneTemplateTerminology t = client(startServer(), 60_000L);

        SceneTemplateTerminology.Terms terms = t.termsOf("WARNING_NOTIFY");

        assertEquals(SceneTemplateTerminology.SOURCE_SCENE, terms.source());
        assertEquals("预警", terms.values().get("warning"));
        assertEquals("学生", terms.values().get("student"));
        assertFalse(terms.degraded());
    }

    @Test
    @DisplayName("没有场景化术语的模板如实返回空，不标降级")
    void templateWithoutTermsReturnsEmpty() throws Exception {
        SceneTemplateTerminology t = client(startServer(), 60_000L);

        SceneTemplateTerminology.Terms terms = t.termsOf("SYSTEM_NOTICE");

        assertTrue(terms.values().isEmpty(), "SYSTEM_NOTICE 没有场景化术语");
        assertEquals(SceneTemplateTerminology.SOURCE_FALLBACK, terms.source());
        assertFalse(terms.degraded(), "配置本身是好的，只是这个模板不需要术语");
    }

    @Test
    @DisplayName("未登记的模板 code 返回空，不抛异常")
    void unknownTemplateCodeSafe() throws Exception {
        SceneTemplateTerminology t = client(startServer(), 60_000L);
        assertTrue(t.termsOf("NOT_REGISTERED").values().isEmpty());
    }

    // ---------------------------------------------------------------- 标题渲染

    @Test
    @DisplayName("标题渲染：兜底标题里的「预警」被场景配置的值替换")
    void rendersTitleWithSceneTerm() throws Exception {
        SceneTemplateTerminology t = client(startServer(), 60_000L);

        String rendered = t.renderTitle("WARNING_NOTIFY", "困难学生预警");

        assertEquals("困难学生预警", rendered, "场景值与原词相同时结果不变");

        // 换一份术语，验证替换真的发生
        body.set("""
                {"code":0,"msg":"ok","data":{"sceneId":"campus","version":"1.0.0",
                 "degraded":false,"metrics":[],"rules":[],
                 "terminology":{"warning":"风险提示","student":"同学"}}}
                """);
        SceneTemplateTerminology t2 = client(startServer(), 0L);
        assertEquals("困难同学风险提示", t2.renderTitle("WARNING_NOTIFY", "困难学生预警"));
    }

    @Test
    @DisplayName("术语不可用时标题原样返回兜底值")
    void fallsBackToTemplateTitle() {
        SceneTemplateTerminology t = client("http://127.0.0.1:9", 60_000L);

        assertEquals("困难学生预警", t.renderTitle("WARNING_NOTIFY", "困难学生预警"));
        assertTrue(t.termsOf("WARNING_NOTIFY").degraded());
    }

    // ---------------------------------------------------------------- 降级

    @Test
    @DisplayName("首次失败且无历史：degraded=true 且 stale=false")
    void firstFailureDegraded() {
        SceneTemplateTerminology t = client("http://127.0.0.1:9", 60_000L);

        SceneTemplateTerminology.Terms terms = t.termsOf("WARNING_NOTIFY");

        assertTrue(terms.degraded());
        assertFalse(terms.stale(), "从未成功过不算「旧值」，是「没有值」");
        assertNotNull(terms.degradeReason());
    }

    @Test
    @DisplayName("先成功后失败：沿用上次术语，标 stale")
    void laterFailureKeepsLastGood() throws Exception {
        SceneTemplateTerminology t = client(startServer(), 0L);
        assertEquals("预警", t.termsOf("WARNING_NOTIFY").values().get("warning"));

        status.set(500);
        SceneTemplateTerminology.Terms after = t.termsOf("WARNING_NOTIFY");

        assertEquals("预警", after.values().get("warning"),
                "刷新失败时最该保住的是上一次的口径");
        assertTrue(after.degraded());
        assertTrue(after.stale(), "必须区分「用的是旧值」而不是「没有值」");
        assertTrue(after.degradeReason().contains("沿用上次成功配置"), after.degradeReason());
    }

    // ---------------------------------------------------------------- 真实配置（关键）

    @Test
    @DisplayName("真实 campus.json 确实含模板需要的术语（t15 的教训：不能只信自造响应体）")
    void realCampusJsonHasTerminologyForTemplates() throws Exception {
        java.nio.file.Path campus = java.nio.file.Path.of("../../config/engine/scenes/campus.json");
        if (!java.nio.file.Files.exists(campus)) {
            campus = java.nio.file.Path.of("config/engine/scenes/campus.json");
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.exists(campus),
                "找不到 campus.json，跳过真实配置验证");

        com.fasterxml.jackson.databind.JsonNode root =
                new ObjectMapper().readTree(java.nio.file.Files.readString(campus));
        com.fasterxml.jackson.databind.JsonNode term = root.path("terminology");

        assertTrue(term.isObject() && term.size() > 0,
                "campus.json 必须有 terminology 段——t15 就是栽在「schema 允许但文件没写」");
        // 模板用到的两个 key 必须真实存在，否则接入了等于没接
        assertEquals("预警", term.path("warning").asText(),
                "campus.json 缺 warning 术语，WARNING_NOTIFY 的标题会永远回退兜底");
        assertEquals("学生", term.path("student").asText());
    }
}
