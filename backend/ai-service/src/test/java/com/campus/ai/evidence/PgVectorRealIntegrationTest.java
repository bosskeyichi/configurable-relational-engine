package com.campus.ai.evidence;

import com.campus.ai.config.AiProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * pgvector 真实写入与召回（§104 E2-4 附加③）。
 *
 * <p>默认跳过；显式开启（口令只从环境变量读，绝不落文件）：
 * <pre>
 * PG_IT_URL=jdbc:postgresql://127.0.0.1:5432/campus_graph \
 * PG_IT_USER=postgres PG_IT_PASSWORD=$PG_PASSWORD OLLAMA_INTEGRATION_URL=http://127.0.0.1:11434 \
 *   mvn -o -pl ai-service test -Dtest=PgVectorRealIntegrationTest
 * </pre>
 *
 * <p>它验的是桩测不到的：真实 pgvector 的向量字面量解析、ON CONFLICT 幂等、
 * {@code <=>} 余弦距离排序、以及 HNSW 索引在真实数据上的行为。
 * 上一轮 vector(8)/vector(1024) 就是"单测全绿、真实写入必炸"的典型。
 */
class PgVectorRealIntegrationTest {

    private static String env(String k) {
        String v = System.getenv(k);
        return v == null || v.isBlank() ? null : v;
    }

    /** 测试用固定租户，避免污染真实租户数据；结束时清理。 */
    private static final String TENANT = "it-vector-test";

    private static javax.sql.DataSource dataSource(String url, String user, String password) {
        // 不用连接池：测试里连接数极少，池化只会多一层要交代的生命周期。
        return new javax.sql.DataSource() {
            @Override
            public Connection getConnection() throws java.sql.SQLException {
                return DriverManager.getConnection(url, user, password);
            }

            @Override
            public Connection getConnection(String u, String p) throws java.sql.SQLException {
                return DriverManager.getConnection(url, u, p);
            }

            @Override
            public java.io.PrintWriter getLogWriter() {
                return null;
            }

            @Override
            public void setLogWriter(java.io.PrintWriter out) {
            }

            @Override
            public void setLoginTimeout(int seconds) {
            }

            @Override
            public int getLoginTimeout() {
                return 0;
            }

            @Override
            public java.util.logging.Logger getParentLogger() {
                return java.util.logging.Logger.getGlobal();
            }

            @Override
            public <T> T unwrap(Class<T> iface) {
                return null;
            }

            @Override
            public boolean isWrapperFor(Class<?> iface) {
                return false;
            }
        };
    }

    private static void cleanup(String url, String user, String password) {
        try (Connection c = DriverManager.getConnection(url, user, password);
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM graph_node_embedding WHERE tenant_id = ?")) {
            ps.setString(1, TENANT);
            ps.executeUpdate();
        } catch (Exception ignored) {
            // 清理失败不掩盖主断言；残留行只影响该测试租户。
        }
    }

    @Test
    @DisplayName("真实 PG：1024 维写入、ON CONFLICT 幂等、<=> 余弦召回按相似度排序")
    void writesAndRecallsOnRealPg() throws Exception {
        String url = env("PG_IT_URL");
        String user = env("PG_IT_USER");
        String pwd = env("PG_IT_PASSWORD");
        String ollama = env("OLLAMA_INTEGRATION_URL");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                url != null && user != null && pwd != null && ollama != null,
                "未提供 PG_IT_URL/PG_IT_USER/PG_IT_PASSWORD/OLLAMA_INTEGRATION_URL，跳过真实 PG 用例");

        cleanup(url, user, pwd);
        PgVectorStore store = new PgVectorStore(dataSource(url, user, pwd), 1024);

        AiProperties props = new AiProperties();
        props.setBaseUrl(ollama);
        OllamaEmbeddingClient emb = new OllamaEmbeddingClient(props, new ObjectMapper(),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
                Duration.ofSeconds(40), OllamaEmbeddingClient.DEFAULT_MODEL);

        // 三条真实语义：两条相近（机器学习/算法竞赛），一条无关（食堂菜品）。
        double[] v1 = emb.embed("学生对机器学习与算法竞赛感兴趣");
        double[] v2 = emb.embed("学生参加算法竞赛和人工智能项目");
        double[] v3 = emb.embed("学生喜欢食堂新菜品与周末聚餐");
        assertEquals(1024, v1.length, "真实模型维数必须与 vector(1024) 一致");

        store.upsertNodeEmbedding(TENANT, "Student", 1L, v1, OllamaEmbeddingClient.DEFAULT_MODEL);
        store.upsertNodeEmbedding(TENANT, "Student", 2L, v2, OllamaEmbeddingClient.DEFAULT_MODEL);
        store.upsertNodeEmbedding(TENANT, "Student", 3L, v3, OllamaEmbeddingClient.DEFAULT_MODEL);

        // 幂等：同一条再写一次不应产生第二行（ON CONFLICT DO UPDATE）。
        store.upsertNodeEmbedding(TENANT, "Student", 1L, v1, OllamaEmbeddingClient.DEFAULT_MODEL);
        assertEquals(3, countRows(url, user, pwd), "重复写入必须更新而不是新增");

        List<PgVectorStore.SemanticHit> hits = store.searchNeighbors(TENANT, v1, 3, -1d);
        assertEquals(3, hits.size(), "三条都该召回（阈值 -1 放开）");
        assertEquals(1L, hits.get(0).nodeId(), "最相似的应该是自己（余弦 1.0）");
        // 语义相近的 2 应排在无关的 3 前面——这条如果反了，说明 <=> 用错或排序方向错。
        assertEquals(2L, hits.get(1).nodeId(), "语义相近的应排在无关文本之前");
        assertEquals(3L, hits.get(2).nodeId(), "无关文本应排最后");
        assertTrue(hits.get(0).score() >= hits.get(1).score(), "分数必须单调不增");

        // 阈值生效：0.9 以上只应有自己。
        List<PgVectorStore.SemanticHit> strict = store.searchNeighbors(TENANT, v1, 10, 0.9d);
        assertEquals(1, strict.size(), "高阈值应只剩自己");

        cleanup(url, user, pwd);
    }

    private static int countRows(String url, String user, String password) throws Exception {
        try (Connection c = DriverManager.getConnection(url, user, password);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM graph_node_embedding WHERE tenant_id = ?")) {
            ps.setString(1, TENANT);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        }
    }

    @Test
    @DisplayName("回填服务真实链路：embed→入库，失败清单为空")
    void backfillAgainstRealPgAndOllama() {
        String url = env("PG_IT_URL");
        String user = env("PG_IT_USER");
        String pwd = env("PG_IT_PASSWORD");
        String ollama = env("OLLAMA_INTEGRATION_URL");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                url != null && user != null && pwd != null && ollama != null,
                "未提供 PG_IT_URL/PG_IT_USER/PG_IT_PASSWORD/OLLAMA_INTEGRATION_URL，跳过真实 PG 用例");

        cleanup(url, user, pwd);
        AiProperties props = new AiProperties();
        props.setBaseUrl(ollama);
        OllamaEmbeddingClient emb = new OllamaEmbeddingClient(props, new ObjectMapper(),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
                Duration.ofSeconds(40), OllamaEmbeddingClient.DEFAULT_MODEL);
        PgVectorStore store = new PgVectorStore(dataSource(url, user, pwd), 1024);
        VectorBackfillService svc = new VectorBackfillService(emb, store);

        List<VectorBackfillService.NodeInput> inputs = new ArrayList<>();
        inputs.add(new VectorBackfillService.NodeInput(TENANT, "Student", 11L, "学生画像 机器学习"));
        inputs.add(new VectorBackfillService.NodeInput(TENANT, "Student", 12L, "学生画像 算法竞赛"));

        VectorBackfillService.BackfillResult r = svc.backfill(inputs);

        assertTrue(r.ok(), "回填必须全成功，实际失败清单: " + r.failures());
        assertEquals(2, r.succeeded());
        assertEquals(2, store.searchNeighbors(TENANT, emb.embed("机器学习"), 10, -1d).size());

        cleanup(url, user, pwd);
    }
}
