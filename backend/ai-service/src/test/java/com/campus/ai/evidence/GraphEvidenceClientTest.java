package com.campus.ai.evidence;

import com.campus.ai.config.AiProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 图证据客户端（§104 E2-4）。
 *
 * <p>用 JDK 自带的 HttpServer 桩一个假 graph-service，走真实 HTTP 路径：
 * 只测"解析与差集算法"用 mock 掉 HTTP 等于没测序列化与路径拼接，而这两处正是出错的地方。
 * 桩服务在本进程内起停，不依赖外部实例。
 */
class GraphEvidenceClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private GraphEvidenceClient client(String body, int status) {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        AiProperties p = new AiProperties();
        p.setGraphBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        return new GraphEvidenceClient(p, mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build(),
                Duration.ofMillis(1500), "ADMIN");
    }

    @Test
    @DisplayName("快照解析：节点与边的 id/类型读出来")
    void parsesSnapshot() {
        String body = """
                {"code":0,"message":"ok","data":{
                  "nodes":[{"id":"S:1","label":"Student"},{"id":"C:1001","label":"Course"}],
                  "edges":[{"id":"E:1","source":"S:1","target":"C:1001","type":"TAKES"}]
                }}""";
        GraphEvidenceClient.Snapshot s = client(body, 200)
                .snapshotAt("Student", "1", Instant.parse("2026-11-25T00:00:00Z"), 1);

        assertEquals(2, s.nodeIds().size());
        assertEquals("Student", s.nodeTypeOf().get("S:1"));
        assertEquals("TAKES", s.edgeTypeOf().get("E:1"));
    }

    @Test
    @DisplayName("差集：新增边按边类型归组，消失节点按类型归组")
    void diffsSnapshots() {
        GraphEvidenceClient.Snapshot before = new GraphEvidenceClient.Snapshot("Student", "1", null,
                java.util.Map.of("S:1", "Student", "C:1001", "Course"),
                java.util.Map.of("E:1", "TAKES"));
        GraphEvidenceClient.Snapshot after = new GraphEvidenceClient.Snapshot("Student", "1", null,
                java.util.Map.of("S:1", "Student", "C:1002", "Course"),
                java.util.Map.of("E:1", "TAKES", "E:2", "TAKES"));

        List<EvidenceTimeline.Delta> deltas = client("{}", 200).diff(before, after);

        // 一条边新增 + 一个课程节点增删
        assertEquals(2, deltas.size());
        assertTrue(deltas.stream().anyMatch(d -> "TAKES".equals(d.edgeType())
                && d.added().contains("E:2")));
        assertTrue(deltas.stream().anyMatch(d -> "Course".equals(d.subjectType())
                && d.added().contains("C:1002") && d.removed().contains("C:1001")));
    }

    @Test
    @DisplayName("非 200 与业务码非 0 都抛 EvidenceUnavailable，不返回空快照")
    void failsLoudly() {
        assertThrows(GraphEvidenceClient.EvidenceUnavailableException.class,
                () -> client("{}", 500).snapshotAt("Student", "1", null, 1));
        assertThrows(GraphEvidenceClient.EvidenceUnavailableException.class,
                () -> client("{\"code\":60004,\"message\":\"租户\"}", 200).snapshotAt("Student", "1", null, 1));
    }

    @Test
    @DisplayName("40002 目标不存在单独成类：业务结果不能报成服务故障（真实链路实测码）")
    void targetNotFoundIsDistinct() {
        GraphEvidenceClient c = client(
                "{\"code\":40002,\"message\":\"目标不存在：节点 S:1 不存在\"}", 200);
        GraphEvidenceClient.TargetNotFoundException e = assertThrows(
                GraphEvidenceClient.TargetNotFoundException.class,
                () -> c.snapshotAt("Student", "1", null, 1));
        assertTrue(e.getMessage().contains("目标不存在"));
    }

    @Test
    @DisplayName("事件解析：缺 eventKey 的行被跳过，不编造 refId")
    void parsesEvents() {
        String body = """
                {"code":0,"message":"ok","data":{"page":1,"size":200,"total":2,"sizeClamped":false,"items":[
                  {"eventKey":"k1","eventType":"TAKES_ADDED","occurredAt":"2026-11-21T00:00:00Z","sceneId":"campus","status":"APPLIED"},
                  {"eventType":"NO_KEY"}
                ]}}""";
        List<EvidenceTimeline.EventFact> facts = client(body, 200)
                .eventsBetween(Instant.parse("2026-11-20T00:00:00Z"), Instant.parse("2026-11-22T00:00:00Z"),
                        "campus", List.of("Student"));

        assertEquals(1, facts.size());
        assertEquals("k1", facts.get(0).eventKey());
        assertNotNull(facts.get(0).occurredAt());
    }

    @Test
    @DisplayName("窗口参数错误直接报错")
    void rejectsBadWindow() {
        GraphEvidenceClient c = client("{}", 200);
        assertThrows(IllegalArgumentException.class,
                () -> c.eventsBetween(null, Instant.now(), null, List.of()));
    }
}
