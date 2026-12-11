package com.campus.ai.evidence;

import com.campus.ai.config.AiProperties;
import com.campus.ai.nlp.TimeParseResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 问句 → 时间窗 → 证据包 编排（§104 E2-4）。
 *
 * <p>桩一个假 graph-service 走真实 HTTP：编排最容易错的地方正是
 * "两次快照取的是不是同一个中心、窗口端点有没有传对"，这些只有真实请求能验。
 */
class TemporalQueryPlannerTest {

    private HttpServer server;
    private final ObjectMapper mapper = new ObjectMapper();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    /** 桩：/api/graph/graph 返回固定两份快照（按 asOf 区分），/api/graph/audit/events 返回一条事件。 */
    private TemporalQueryPlanner planner() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/graph/graph", ex -> {
                String q = ex.getRequestURI().getQuery();
                boolean late = q != null && q.contains("2026-11-25");
                String body = late
                        ? "{\"code\":0,\"data\":{\"nodes\":[{\"id\":\"S:1\",\"label\":\"Student\"},"
                          + "{\"id\":\"C:1002\",\"label\":\"Course\"}],"
                          + "\"edges\":[{\"id\":\"E:2\",\"type\":\"TAKES\"}]}}"
                        : "{\"code\":0,\"data\":{\"nodes\":[{\"id\":\"S:1\",\"label\":\"Student\"}],"
                          + "\"edges\":[]}}";
                byte[] b = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            server.createContext("/api/graph/audit/events", ex -> {
                String body = "{\"code\":0,\"data\":{\"items\":[{\"eventKey\":\"k1\","
                        + "\"eventType\":\"TAKES_ADDED\",\"occurredAt\":\"2026-11-21T00:00:00Z\","
                        + "\"sceneId\":\"campus\",\"status\":\"APPLIED\"}]}}";
                byte[] b = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            server.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        AiProperties props = new AiProperties();
        props.setGraphBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        GraphEvidenceClient client = new GraphEvidenceClient(props, mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build(),
                Duration.ofMillis(2000), "ADMIN");
        // 固定时间解析器：返回「11-20 到 11-25」，避免依赖真实 NLP 实现。
        NaturalTimeParserFixed fixed = new NaturalTimeParserFixed();
        return new TemporalQueryPlanner(client, fixed, ZoneId.of("Asia/Shanghai"));
    }

    /** 测试替身：把任何问句解析成固定窗口。 */
    private static class NaturalTimeParserFixed implements com.campus.ai.nlp.NaturalTimeParser {
        @Override
        public TimeParseResult parse(String text, Instant anchor, ZoneId zone) {
            if (text != null && text.contains("说不出")) {
                return new TimeParseResult(TimeParseResult.Status.CLARIFY, null, null, null, null, "您指哪一次？");
            }
            if (text != null && text.contains("无时间")) {
                return new TimeParseResult(TimeParseResult.Status.UNSUPPORTED, null, null, null, null, null);
            }
            return TimeParseResult.resolved(Instant.parse("2026-11-20T00:00:00Z"),
                    Instant.parse("2026-11-25T00:00:00Z"), "11-20到11-25", "FIXED");
        }
    }

    @Test
    @DisplayName("真实链路：问句→窗口→两次快照→差集+事件→证据包，编号与来源齐全")
    void plansAgainstRealEndpoint() {
        TemporalQueryPlanner.Plan plan = planner()
                .planByQuestion("这个学生最近怎么变的", "Student", "1", Instant.parse("2026-11-26T00:00:00Z"));

        assertFalse(plan.needsClarification());
        assertFalse(plan.degraded());
        assertNotNull(plan.from());
        // 差集产两条（课程节点增删一条、TAKES 边新增一条）+ 事件一条 = 3
        assertEquals(3, plan.evidences().size(), "差集两条 + 事件一条");
        assertEquals("E1", plan.evidences().get(0).refId());
        for (EvidenceUnit u : plan.evidences()) {
            assertNotNull(u.source());
            assertFalse(u.source().isBlank());
        }
    }

    @Test
    @DisplayName("澄清态：解析器返回 CLARIFY 时不查图，把问题交回用户")
    void asksForClarification() {
        TemporalQueryPlanner.Plan plan = planner()
                .planByQuestion("说不出是哪次", "Student", "1", Instant.parse("2026-11-26T00:00:00Z"));

        assertTrue(plan.needsClarification());
        assertNull(plan.from());
        assertTrue(plan.evidences().isEmpty());
    }

    @Test
    @DisplayName("无时间表达不替用户猜窗口")
    void doesNotGuessWindow() {
        TemporalQueryPlanner.Plan plan = planner()
                .planByQuestion("无时间 这个学生怎么样", "Student", "1", Instant.parse("2026-11-26T00:00:00Z"));

        assertTrue(plan.needsClarification());
    }

    @Test
    @DisplayName("窗口反转自动纠正；超 31 天自动收敛")
    void normalizesWindow() {
        TemporalQueryPlanner.Plan reversed = planner().planWindow("Student", "1",
                Instant.parse("2026-11-25T00:00:00Z"), Instant.parse("2026-11-20T00:00:00Z"));
        assertFalse(reversed.from().isAfter(reversed.to()));

        TemporalQueryPlanner.Plan wide = planner().planWindow("Student", "1",
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-12-31T00:00:00Z"));
        assertFalse(EvidenceTimeline.exceedsWindow(wide.from(), wide.to(), TemporalQueryPlanner.MAX_WINDOW_DAYS));
    }

    @Test
    @DisplayName("图服务不可用 → degraded=true 且证据为空，不伪造「没有变化」")
    void degradesWhenGraphDown() {
        AiProperties props = new AiProperties();
        props.setGraphBaseUrl("http://127.0.0.1:9");
        GraphEvidenceClient dead = new GraphEvidenceClient(props, mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(200)).build(),
                Duration.ofMillis(300), "ADMIN");
        TemporalQueryPlanner.Plan plan = new TemporalQueryPlanner(dead, new NaturalTimeParserFixed(),
                ZoneId.of("Asia/Shanghai"))
                .planWindow("Student", "1", Instant.parse("2026-11-20T00:00:00Z"), Instant.parse("2026-11-25T00:00:00Z"));

        assertTrue(plan.degraded());
        assertNotNull(plan.degradedReason());
        assertTrue(plan.evidences().isEmpty());
    }

    @Test
    @DisplayName("引用清单逐条带编号与来源")
    void citationLines() {
        TemporalQueryPlanner.Plan plan = planner()
                .planByQuestion("最近变化", "Student", "1", Instant.parse("2026-11-26T00:00:00Z"));
        List<String> lines = TemporalQueryPlanner.citationLines(plan.evidences());
        assertEquals(plan.evidences().size(), lines.size());
        assertTrue(lines.get(0).startsWith("[E1]"));
    }
}
