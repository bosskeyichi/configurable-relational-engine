package com.campus.user.service;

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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 画像标签展示名（第十六轮 t34）。
 *
 * <p>三类必须覆盖：配置有该 code、配置缺该 code 回落、配置服务不可用降级。
 *
 * <p><b>本类的局限</b>：响应体是手写的，它符合 schema 但证明不了「campus.json 里
 * 真的写了这些 tag code」。t15 的教训正是这个——单测全绿而配置文件里根本没有那一段。
 * 因此另有 {@link #realCampusJsonHasTagTerminology()} 直接读配置文件验证。
 */
class PortraitTagLabelServiceTest {

    private static final String BODY = """
            {"code":0,"msg":"ok","data":{
              "sceneId":"campus","version":"1.0.0","degraded":false,"degradeReason":null,
              "metrics":[],"rules":[],
              "terminology":{"BOOKWORM":"书虫型","EXAM_PREP":"考研党","student":"学生"}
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

    private PortraitTagLabelService client(String baseUrl, long cacheMillis) {
        SceneConfigFetcher fetcher = new SceneConfigFetcher(baseUrl, "terminology", new ObjectMapper(),
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(300)).build(),
                Duration.ofMillis(800), cacheMillis);
        return new PortraitTagLabelService(fetcher);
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

    // ---------------------------------------------------------------- 配置有该 code

    @Test
    @DisplayName("配置有该 code：用配置的中文名，标 source=scene")
    void labelFromScene() throws Exception {
        PortraitTagLabelService s = client(startServer(), 60_000L);

        PortraitTagLabelService.Labels labels = s.labelsOf(List.of("BOOKWORM", "EXAM_PREP"));

        assertEquals("书虫型", labels.values().get("BOOKWORM"));
        assertEquals("考研党", labels.values().get("EXAM_PREP"));
        assertEquals(PortraitTagLabelService.SOURCE_SCENE, labels.perCodeSources().get("BOOKWORM"));
        assertFalse(labels.degraded());
    }

    @Test
    @DisplayName("批量解析：一次请求只取一份快照（不逐个查）")
    void batchReadsSnapshotOnce() throws Exception {
        PortraitTagLabelService s = client(startServer(), 60_000L);
        s.labelsOf(List.of("BOOKWORM", "EXAM_PREP", "SOCIAL"));
        assertEquals(1, hitCount.get(), "N 个 code 只该触发一次上游请求");
    }

    // ---------------------------------------------------------------- 配置缺该 code

    @Test
    @DisplayName("配置缺该 code：回落 code 本身，不回落历史 tag_name")
    void missingCodeFallsBackToCode() throws Exception {
        PortraitTagLabelService s = client(startServer(), 60_000L);

        PortraitTagLabelService.Labels labels = s.labelsOf(List.of("UNKNOWN_TAG"));

        assertEquals("UNKNOWN_TAG", labels.values().get("UNKNOWN_TAG"),
                "缺 code 时回落 code 本身——回落历史 tag_name 会让同一字段有两个来源");
        assertEquals(PortraitTagLabelService.SOURCE_CODE, labels.perCodeSources().get("UNKNOWN_TAG"));
        assertFalse(labels.degraded(), "配置本身是好的，只是没这个 code");
    }

    @Test
    @DisplayName("混合：部分命中配置、部分回落 code，各自标注来源")
    void mixedCodes() throws Exception {
        PortraitTagLabelService s = client(startServer(), 60_000L);

        PortraitTagLabelService.Labels labels = s.labelsOf(List.of("BOOKWORM", "NOPE"));

        assertEquals("书虫型", labels.values().get("BOOKWORM"));
        assertEquals("NOPE", labels.values().get("NOPE"));
        assertEquals(PortraitTagLabelService.SOURCE_SCENE, labels.perCodeSources().get("BOOKWORM"));
        assertEquals(PortraitTagLabelService.SOURCE_CODE, labels.perCodeSources().get("NOPE"));
    }

    // ---------------------------------------------------------------- 配置服务不可用

    @Test
    @DisplayName("配置服务不可用：全部回落 code，标 degraded 且 stale=false")
    void configUnavailableDegrades() {
        PortraitTagLabelService s = client("http://127.0.0.1:9", 60_000L);

        PortraitTagLabelService.Labels labels = s.labelsOf(List.of("BOOKWORM"));

        assertEquals("BOOKWORM", labels.values().get("BOOKWORM"),
                "降级时回落 code，不是历史 tag_name");
        assertTrue(labels.degraded());
        assertFalse(labels.stale(), "从未成功过不算「旧值」");
        assertNotNull(labels.degradeReason());
    }

    @Test
    @DisplayName("先成功后失败：沿用上次配置的中文名，标 stale")
    void laterFailureKeepsLastGood() throws Exception {
        PortraitTagLabelService s = client(startServer(), 0L);
        assertEquals("书虫型", s.labelOf("BOOKWORM"));

        status.set(500);
        PortraitTagLabelService.Labels after = s.labelsOf(List.of("BOOKWORM"));

        assertEquals("书虫型", after.values().get("BOOKWORM"),
                "刷新失败时最该保住的是上一次的口径");
        assertTrue(after.degraded());
        assertTrue(after.stale(), "必须区分「用的是旧值」而不是「没有值」");
        assertTrue(after.degradeReason().contains("沿用上次成功配置"), after.degradeReason());
    }

    // ---------------------------------------------------------------- 边界

    @Test
    @DisplayName("空列表与空 code 安全：不抛异常，不产生空 key")
    void emptyInputsSafe() throws Exception {
        PortraitTagLabelService s = client(startServer(), 60_000L);

        assertTrue(s.labelsOf(List.of()).values().isEmpty());
        assertTrue(s.labelsOf(null).values().isEmpty());
        assertTrue(s.labelsOf(java.util.Arrays.asList("", null)).values().isEmpty());
    }

    // ---------------------------------------------------------------- 真实配置（关键）

    @Test
    @DisplayName("真实 campus.json 确实含标签术语（t15 的教训：不能只信自造响应体）")
    void realCampusJsonHasTagTerminology() throws Exception {
        java.nio.file.Path campus = java.nio.file.Path.of("../../config/engine/scenes/campus.json");
        if (!java.nio.file.Files.exists(campus)) {
            campus = java.nio.file.Path.of("config/engine/scenes/campus.json");
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.exists(campus),
                "找不到 campus.json，跳过真实配置验证");

        com.fasterxml.jackson.databind.JsonNode root =
                new ObjectMapper().readTree(java.nio.file.Files.readString(campus));
        com.fasterxml.jackson.databind.JsonNode term = root.path("terminology");

        // 数据库里真实存在的两个 tag_code 必须在配置里有中文名，
        // 否则「接入了等于没接」——全部回落 code
        assertEquals("书虫型", term.path("BOOKWORM").asText(),
                "campus.json 缺 BOOKWORM，标签展示会永远回落 code");
        assertEquals("考研党", term.path("EXAM_PREP").asText());
    }
}
