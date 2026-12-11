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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 图节点目录客户端（§104 E2-4 追加：回填需要真实节点清单）。
 *
 * <p>用 JDK 自带 HttpServer 桩一个假 graph-service 走真实 HTTP 路径：
 * 路径拼接、分页参数、字段名与 id 反解正是出错的地方，mock 掉 HTTP 这些一处都测不到。
 */
class GraphNodeCatalogClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private GraphNodeCatalogClient clientWith(String body, int status) {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", ex -> {
                byte[] b = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(status, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            server.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        AiProperties props = new AiProperties();
        props.setGraphBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        return new GraphNodeCatalogClient(props, mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build(),
                Duration.ofMillis(1500));
    }

    @Test
    @DisplayName("解析：globalId 反解出数值业务 id，属性原样带出")
    void parsesPage() {
        String body = """
                {"code":0,"message":"ok","data":{"page":1,"size":500,"total":2,"totalPages":1,
                  "snapshotTruncated":false,"items":[
                    {"globalId":"S:20210001","nodeType":"Student",
                     "props":{"deptName":"数学学院","grade":"2021","potentialScore":86}},
                    {"globalId":"C:1001","nodeType":"Course",
                     "props":{"credit":2,"courseType":"必修"}}
                  ]}}""";
        GraphNodeCatalogClient.NodePage page = clientWith(body, 200).page(null, 1, 500);

        assertEquals(1, page.totalPages());
        assertEquals(2, page.total());
        assertEquals(2, page.items().size());
        GraphNodeCatalogClient.CatalogNode s = page.items().get(0);
        assertEquals("S:20210001", s.globalId());
        assertEquals("Student", s.nodeType());
        assertEquals(20210001L, s.nodeId());
        assertEquals("数学学院", s.props().get("deptName"));
        // 数值属性不能被转成字符串：下游拼语义文本时会写成 score=86 而不是 score="86"
        assertEquals(86L, s.props().get("potentialScore"));
    }

    @Test
    @DisplayName("业务 id 非数值的节点被跳过并计数，不编一个 id 顶上")
    void skipsNonNumericId() {
        String body = """
                {"code":0,"data":{"page":1,"size":500,"total":2,"totalPages":1,"snapshotTruncated":false,
                  "items":[
                    {"globalId":"X:abc","nodeType":"Weird","props":{}},
                    {"globalId":"S:1","nodeType":"Student","props":{}}
                  ]}}""";
        GraphNodeCatalogClient.NodePage page = clientWith(body, 200).page(null, 1, 500);

        assertEquals(1, page.items().size(), "非数值主键无法写进 bigint 列，必须跳过");
        assertEquals("S:1", page.items().get(0).globalId());
    }

    @Test
    @DisplayName("业务码非 0 抛 EvidenceUnavailable，不返回空目录")
    void failsOnBusinessCode() {
        GraphEvidenceClient.EvidenceUnavailableException e = assertThrows(
                GraphEvidenceClient.EvidenceUnavailableException.class,
                () -> clientWith("{\"code\":30003,\"message\":\"内部接口令牌无效\"}", 200)
                        .page(null, 1, 500));
        assertTrue(e.getMessage().contains("30003"));
    }

    @Test
    @DisplayName("非 200 抛 EvidenceUnavailable：空目录与取不到必须分开")
    void failsOnHttpError() {
        assertThrows(GraphEvidenceClient.EvidenceUnavailableException.class,
                () -> clientWith("{}", 500).page(null, 1, 500));
    }

    @Test
    @DisplayName("globalId 反解：default 无前缀、其他租户带竖线前缀，两种都对")
    void businessIdShapes() {
        assertEquals("1", GraphNodeCatalogClient.businessIdOf("S:1"));
        assertEquals("20210001", GraphNodeCatalogClient.businessIdOf("S:20210001"));
        assertEquals("1", GraphNodeCatalogClient.businessIdOf("t2|S:1"));
        assertEquals("1001", GraphNodeCatalogClient.businessIdOf("t2|C:1001"));
        assertNull(GraphNodeCatalogClient.businessIdOf(""));
        assertNull(GraphNodeCatalogClient.businessIdOf(null));
    }

    @Test
    @DisplayName("翻页：按 totalPages 翻完，不是遇到空页就停")
    void followsTotalPages() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/graph/admin/node-catalog", ex -> {
                String q = ex.getRequestURI().getQuery();
                boolean second = q != null && q.contains("page=2");
                String id = second ? "S:2" : "S:1";
                String body = "{\"code\":0,\"data\":{\"page\":" + (second ? 2 : 1)
                        + ",\"size\":500,\"total\":2,\"totalPages\":2,\"snapshotTruncated\":false,"
                        + "\"items\":[{\"globalId\":\"" + id + "\",\"nodeType\":\"Student\",\"props\":{}}]}}";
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
        GraphNodeCatalogClient client = new GraphNodeCatalogClient(props, mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build(),
                Duration.ofMillis(1500));

        List<GraphNodeCatalogClient.CatalogNode> nodes = client.allNodes();

        assertEquals(2, nodes.size(), "two pages must both be read");
        assertEquals("S:1", nodes.get(0).globalId());
        assertEquals("S:2", nodes.get(1).globalId());
    }

    @Test
    @DisplayName("stats 出参：nodeCount/byType/snapshotTruncated 齐备且类型正确")
    void parsesStats() {
        String body = """
                {"code":0,"data":{"nodeCount":1185,"edgeCount":7733,"maxNodes":5000,
                  "snapshotTruncated":false,"byType":{"Student":800,"Course":100}}}""";
        Map<String, Object> stats = clientWith(body, 200).stats();

        assertEquals(1185, stats.get("nodeCount"));
        assertEquals(false, stats.get("snapshotTruncated"));
        assertNotNull(stats.get("byType"));
        assertEquals(800, ((Map<?, ?>) stats.get("byType")).get("Student"));
    }
}
