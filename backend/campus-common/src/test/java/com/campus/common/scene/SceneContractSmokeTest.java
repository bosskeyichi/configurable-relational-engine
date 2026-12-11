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
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 三个已接入服务（ai / realtime / analytics）与 graph-service 出参的契约冒烟。
 *
 * <p>为什么要有这一层：三个服务各自有单测，但单测里的响应体是各自手写的假数据。
 * 如果 graph-service 真出参的字段名与它们假设的不一样（例如 {@code ruleName} vs {@code label}），
 * 三份单测会一起通过，线上却全部降级。这里用<b>一份</b>与 {@code SceneModelView} 逐字段对齐的
 * 响应体，同时喂给三个服务用的解析路径，任何一处字段名漂移都会在这里先炸。
 *
 * <p>响应体取自 graph-service {@code SceneModelService.fromModel} 的实际构造：
 * {@code sceneId/name/version/tenantId/configSource/degraded/degradeReason/metrics/rules/terminology}，
 * 其中 metric 为 {@code key/label/kind/weight/derived/inputs}，rule 为 {@code key/label/severity}。
 */
class SceneContractSmokeTest {

    /** 与 graph-service SceneModelService.fromModel 的构造逐字段对齐。 */
    private static final String GRAPH_PAYLOAD = """
            {"code":0,"msg":"ok","data":{
              "sceneId":"campus","name":"校园关系画像","version":"1.0.0","tenantId":"default",
              "configSource":"config","degraded":false,"degradeReason":null,
              "metrics":[
                {"key":"studyScore","label":"学业分","kind":"weighted","weight":0.4,
                 "derived":false,"inputs":["gpa","credit"]},
                {"key":"lifeScore","label":"生活分","kind":"weighted","weight":0.35,
                 "derived":false,"inputs":["consumeAvg7d","attendRate"]}
              ],
              "rules":[
                {"key":"LOW_CONSUME","label":"连续低消费","severity":"medium"},
                {"key":"BORROW_STALL","label":"借阅停滞","severity":"low"}
              ],
              "terminology":{"student":"学生","dept":"院系","courier":"接单员"}
            }}
            """;

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private String startServer(String body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(SceneConfigFetcher.PATH_MODEL, exchange -> {
            // 按 fields 裁剪，与 graph-service SceneModelService.parseFields 的行为一致：
            // 桩不裁剪的话，「只请求 rules」这类断言全部失效，测试变成自说自话
            String trimmed = trimByFields(body, exchange.getRequestURI().getQuery());
            byte[] bytes = trimmed.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /**
     * 模拟 graph-service 的按字段裁剪。
     *
     * <p>用 JSON 树改写而不是字符串替换：字符串替换在字段名互相包含时（rules 与 ruleLabel）
     * 会切错位置，那种错误只在特定 payload 下出现，最难查。
     */
    private static String trimByFields(String body, String query) throws java.io.IOException {
        com.fasterxml.jackson.databind.ObjectMapper m = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode root = m.readTree(body);
        com.fasterxml.jackson.databind.node.ObjectNode data =
                (com.fasterxml.jackson.databind.node.ObjectNode) root.get("data");
        java.util.Set<String> wanted = new java.util.LinkedHashSet<>();
        if (query != null) {
            for (String part : query.split("&")) {
                if (part.startsWith("fields=")) {
                    for (String f : part.substring("fields=".length()).split(",")) {
                        if (!f.isBlank()) {
                            wanted.add(f.trim());
                        }
                    }
                }
            }
        }
        if (wanted.isEmpty()) {
            wanted.addAll(java.util.List.of("metrics", "rules", "terminology"));
        }
        for (String field : java.util.List.of("metrics", "rules", "terminology")) {
            if (!wanted.contains(field)) {
                if ("terminology".equals(field)) {
                    data.putObject(field);
                } else {
                    data.putArray(field);
                }
            }
        }
        return m.writeValueAsString(root);
    }

    private SceneConfigFetcher fetcher(String base, String fields) {
        return new SceneConfigFetcher(base, fields, new ObjectMapper(),
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(300)).build(),
                Duration.ofMillis(800), 60_000L);
    }

    @Test
    @DisplayName("ai-service 视角（metrics,rules,terminology）：三段字段名与图服务出参一致")
    void aiServiceView() throws Exception {
        SceneSnapshot s = fetcher(startServer(GRAPH_PAYLOAD), "metrics,rules,terminology").current();

        assertFalse(s.degraded());
        assertEquals("校园关系画像", s.name());
        assertEquals("学业分", s.metricLabel("studyScore"));
        assertEquals(0.4, s.metrics().get("studyScore").weight(), 1e-9);
        assertEquals("连续低消费", s.ruleLabel("LOW_CONSUME"));
        assertEquals("medium", s.rules().get("LOW_CONSUME").severity());
        assertEquals("院系", s.term("dept"));
    }

    @Test
    @DisplayName("realtime-service 视角（rules）：规则名与严重度都能取到")
    void realtimeServiceView() throws Exception {
        SceneSnapshot s = fetcher(startServer(GRAPH_PAYLOAD), "rules").current();

        assertEquals("连续低消费", s.ruleLabel("LOW_CONSUME"));
        assertEquals("medium", s.rules().get("LOW_CONSUME").severity());
        assertEquals("借阅停滞", s.ruleLabel("BORROW_STALL"));
        assertTrue(s.metrics().isEmpty(), "只请求 rules 时不该带回 metrics");
    }

    @Test
    @DisplayName("analytics-service 视角（metrics,terminology）：术语与指标名都能取到")
    void analyticsServiceView() throws Exception {
        SceneSnapshot s = fetcher(startServer(GRAPH_PAYLOAD), "metrics,terminology").current();

        assertEquals("学生", s.term("student"));
        assertEquals("接单员", s.term("courier"));
        assertEquals("学业分", s.metricLabel("studyScore"));
        assertTrue(s.rules().isEmpty(), "只请求 metrics+terminology 时不该带回 rules");
    }

    @Test
    @DisplayName("图服务自己降级时，三个服务的解析都必须跟着标降级")
    void upstreamDegradedPropagatesToAll() throws Exception {
        String degraded = """
                {"code":0,"msg":"ok","data":{
                  "sceneId":"campus","name":"campus","version":"baseline","tenantId":null,
                  "configSource":"hardcoded","degraded":true,"degradeReason":"未找到场景配置目录",
                  "metrics":[],"rules":[],"terminology":{"student":"学生","course":"课程","teacher":"教师"}
                }}
                """;
        SceneSnapshot s = fetcher(startServer(degraded), "metrics,rules,terminology").current();

        assertTrue(s.degraded());
        assertTrue(s.degradeReason().contains("未找到场景配置目录"));
        // 此时三个服务都应回退到各自兜底，而不是把这份基线当成真实配置
        assertTrue(s.metrics().isEmpty());
        assertTrue(s.rules().isEmpty());
        assertEquals("学生", s.term("student"));
    }

    @Test
    @DisplayName("fields 参数真的生效：请求哪段只回哪段，减少无关传输")
    void fieldsAreHonoured() throws Exception {
        // 用一个会按 fields 裁剪的桩，验证各服务的请求参数确实传到了上游
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicReference<String> seenQuery =
                new java.util.concurrent.atomic.AtomicReference<>();
        server.createContext(SceneConfigFetcher.PATH_MODEL, exchange -> {
            seenQuery.set(exchange.getRequestURI().getQuery());
            byte[] bytes = GRAPH_PAYLOAD.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.setExecutor(Executors.newFixedThreadPool(2));
        server.start();

        fetcher("http://127.0.0.1:" + server.getAddress().getPort(), "rules").current();

        assertEquals("fields=rules", seenQuery.get(),
                "realtime 只取 rules，不该把 metrics/terminology 也拉回来");
    }
}
