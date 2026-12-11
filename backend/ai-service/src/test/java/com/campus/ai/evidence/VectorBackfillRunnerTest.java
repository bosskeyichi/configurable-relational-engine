package com.campus.ai.evidence;

import com.campus.ai.config.AiProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回填编排（§104 E2-4，MEMORY §115 遗留项）。
 *
 * <p>真件组合：节点目录走真实 HTTP（桩 graph-service），嵌入走真实 HTTP（桩 Ollama），
 * 入库走真实 {@link PgVectorStore}（JDBC 用动态代理记录 SQL 与参数）。
 * 这样验的是"目录 → 文本 → 向量 → SQL"整条链路，以及回填前后核对是否真的取了两次。
 */
class VectorBackfillRunnerTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    /** 记录执行的 SQL 与第一批参数，供断言"确实写入了正确的 (tenant,type,id)"。 */
    private static final List<String> EXECUTED = new ArrayList<>();
    private static final List<Object> BOUND = new ArrayList<>();

    private DataSource recordingDataSource() {
        return (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    if (!"getConnection".equals(method.getName())) {
                        return null;
                    }
                    Connection conn = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                            new Class<?>[]{Connection.class}, (p2, m2, a2) -> {
                                if ("prepareStatement".equals(m2.getName())) {
                                    return preparedStatement((String) a2[0]);
                                }
                                if ("close".equals(m2.getName())) {
                                    return null;
                                }
                                return null;
                            });
                    return conn;
                });
    }

    private PreparedStatement preparedStatement(String sql) {
        InvocationHandler handler = (p3, m3, a3) -> {
            if ("setString".equals(m3.getName())) {
                BOUND.add(a3[1]);
                return null;
            }
            if ("setLong".equals(m3.getName()) || "setInt".equals(m3.getName())) {
                BOUND.add(a3[1]);
                return null;
            }
            if ("setDouble".equals(m3.getName())) {
                BOUND.add(a3[1]);
                return null;
            }
            if ("executeUpdate".equals(m3.getName())) {
                EXECUTED.add(sql);
                return 1;
            }
            if ("executeQuery".equals(m3.getName())) {
                return emptyResultSet();
            }
            if ("close".equals(m3.getName())) {
                return null;
            }
            return null;
        };
        return (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, handler);
    }

    /** 空结果集：分布统计拿 0 行，正是"回填前表是空的"真实场景。 */
    private java.sql.ResultSet emptyResultSet() {
        return (java.sql.ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{java.sql.ResultSet.class}, (p4, m4, a4) ->
                        "next".equals(m4.getName()) ? false : null);
    }

    private void startStub(int catalogTotal, boolean emptyItems) {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/graph/admin/node-catalog/stats", ex -> {
                String body = "{\"code\":0,\"data\":{\"nodeCount\":" + catalogTotal
                        + ",\"edgeCount\":0,\"maxNodes\":5000,\"snapshotTruncated\":false,"
                        + "\"byType\":{\"Student\":" + catalogTotal + "}}}";
                respond(ex, body);
            });
            server.createContext("/api/graph/admin/node-catalog", ex -> {
                StringBuilder items = new StringBuilder();
                if (!emptyItems) {
                    for (int i = 1; i <= catalogTotal; i++) {
                        if (items.length() > 0) {
                            items.append(',');
                        }
                        items.append("{\"globalId\":\"S:").append(20000000 + i)
                                .append("\",\"nodeType\":\"Student\",\"props\":{\"deptName\":\"计算机学院\"}}");
                    }
                }
                String body = "{\"code\":0,\"data\":{\"page\":1,\"size\":500,\"total\":" + catalogTotal
                        + ",\"totalPages\":1,\"snapshotTruncated\":false,\"items\":[" + items + "]}}";
                respond(ex, body);
            });
            server.createContext("/api/embed", ex -> {
                String req = new String(ex.getRequestBody().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
                int count = Math.max(1, req.split(",").length > 0 ? countInputs(req) : 1);
                StringBuilder sb = new StringBuilder("{\"embeddings\":[");
                for (int i = 0; i < count; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(vector());
                }
                sb.append("]}");
                respond(ex, sb.toString());
            });
            server.createContext("/api/embeddings", ex -> respond(ex, "{\"embedding\":" + vector() + "}"));
            server.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 数一数请求里 input 数组有几个元素（按引号数量粗算够用，桩只验条数）。 */
    private static int countInputs(String json) {
        int idx = json.indexOf("\"input\":[");
        if (idx < 0) {
            return 1;
        }
        int end = json.indexOf(']', idx);
        if (end < 0) {
            return 1;
        }
        String arr = json.substring(idx, end);
        int n = 0;
        for (int i = 0; i < arr.length(); i++) {
            if (arr.charAt(i) == '"' && (i == 0 || arr.charAt(i - 1) == '[' || arr.charAt(i - 1) == ',')) {
                n++;
            }
        }
        return Math.max(1, n);
    }

    private static String vector() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < 1024; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("0.01");
        }
        return sb.append(']').toString();
    }

    private static void respond(com.sun.net.httpserver.HttpExchange ex, String body) {
        try {
            byte[] b = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private VectorBackfillRunner runner() {
        AiProperties props = new AiProperties();
        props.setGraphBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        props.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        ObjectMapper mapper = new ObjectMapper();
        GraphNodeCatalogClient catalog = new GraphNodeCatalogClient(props, mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build(),
                Duration.ofMillis(2000));
        OllamaEmbeddingClient embedding = new OllamaEmbeddingClient(props, mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build(),
                Duration.ofSeconds(10), OllamaEmbeddingClient.DEFAULT_MODEL);
        PgVectorStore store = new PgVectorStore(recordingDataSource(), 1024);
        return new VectorBackfillRunner(catalog, new VectorBackfillService(embedding, store), store);
    }

    @Test
    @DisplayName("全链路：取目录→批量嵌入→upsert，逐条写入正确的 (tenant,type,id)")
    void backfillsFromRealCatalog() {
        EXECUTED.clear();
        BOUND.clear();
        startStub(3, false);

        VectorBackfillRunner.RunnerResult result = runner().run(null, 32, 0);

        assertTrue(result.ok(), "全部成功时 ok 必须为 true");
        assertEquals(3, result.catalogNodes());
        assertEquals(3, result.backfill().succeeded());
        assertEquals(0, result.backfill().failed());
        assertTrue(result.backfill().batches() >= 1);
        assertEquals(3, EXECUTED.size(), "三个节点三条 upsert");
        assertTrue(EXECUTED.get(0).contains("ON CONFLICT"),
                "幂等靠 ON CONFLICT，SQL 里必须有它");
        assertTrue(BOUND.contains("default"), "租户必须写进参数");
        assertTrue(BOUND.contains("Student"), "节点类型必须写进参数");
        assertTrue(BOUND.contains(20000001L), "节点 id 必须写进参数");
    }

    @Test
    @DisplayName("回填前后各取一次分布：核对不是只跑一次就下结论")
    void takesDistributionBeforeAndAfter() {
        EXECUTED.clear();
        startStub(2, false);

        VectorBackfillRunner.RunnerResult result = runner().run(null, 32, 0);

        assertNotNull(result.before(), "回填前必须有分布");
        assertNotNull(result.after(), "回填后必须有分布");
        assertTrue(result.checks().stream().anyMatch(c -> c.contains("回填前条数")),
                "核对清单里必须写明前后条数对照");
        assertTrue(result.checks().stream().anyMatch(c -> c.contains("维数分布")),
                "核对清单里必须写明维数分布");
    }

    @Test
    @DisplayName("目录为空：catalogEmpty=true 且 ok=false，不把「0 条」说成回填完成")
    void emptyCatalogIsExplicit() {
        startStub(0, true);

        VectorBackfillRunner.RunnerResult result = runner().run(null, 32, 0);

        assertTrue(result.catalogEmpty());
        assertFalse(result.ok());
        assertTrue(result.checks().stream().anyMatch(c -> c.contains("没有可回填的节点")));
    }

    @Test
    @DisplayName("图服务不可用：degraded=true 带原因，不当成「图里 0 个节点」")
    void graphDownIsDegraded() {
        AiProperties props = new AiProperties();
        props.setGraphBaseUrl("http://127.0.0.1:9");
        props.setBaseUrl("http://127.0.0.1:9");
        ObjectMapper mapper = new ObjectMapper();
        GraphNodeCatalogClient catalog = new GraphNodeCatalogClient(props, mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(200)).build(),
                Duration.ofMillis(300));
        OllamaEmbeddingClient embedding = new OllamaEmbeddingClient(props, mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(200)).build(),
                Duration.ofMillis(300), OllamaEmbeddingClient.DEFAULT_MODEL);
        PgVectorStore store = new PgVectorStore(recordingDataSource(), 1024);
        VectorBackfillRunner runner = new VectorBackfillRunner(catalog,
                new VectorBackfillService(embedding, store), store);

        VectorBackfillRunner.RunnerResult result = runner.run(null, 32, 0);

        assertTrue(result.degraded());
        assertNotNull(result.degradedReason());
        assertFalse(result.ok());
        assertFalse(result.catalogEmpty(), "降级不能被说成目录为空");
    }

    @Test
    @DisplayName("nodeType 过滤：只回填指定类型")
    void filtersByType() {
        EXECUTED.clear();
        startStub(2, false);

        VectorBackfillRunner.RunnerResult result = runner().run("Course", 32, 0);

        // 桩里全是 Student，按 Course 过滤后应为空
        assertTrue(result.catalogEmpty());
        assertEquals(2, result.skipped(), "被过滤掉的节点计入 skipped");
    }

    @Test
    @DisplayName("limit 只在回填条数上生效，不改变目录节点数报告")
    void appliesLimit() {
        EXECUTED.clear();
        startStub(5, false);

        VectorBackfillRunner.RunnerResult result = runner().run(null, 32, 2);

        assertEquals(5, result.catalogNodes());
        assertEquals(2, result.backfill().succeeded());
        assertTrue(result.checks().stream().anyMatch(c -> c.contains("limit=2")));
    }
}
