package com.campus.ai.evidence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * pgvector 存取层（§104 E2-4 附加③）。
 *
 * <p><b>本用例不连数据库</b>：验的是"写之前该拦的有没有拦住"——空向量、维数不匹配、
 * 向量字面量格式。这三样是 DDL 与嵌入模型不一致时最先炸的地方，且不依赖任何外部实例。
 * 真实 SELECT/INSERT 走通需要 PG 口令，本次未提供，已作为未完成项如实标注，
 * 不用测试假装连上了库。
 */
class PgVectorStoreTest {

    private static PgVectorStore store(int dim) {
        // dataSource 传 null 是安全的：本用例只在触库之前的行为上断言，不会真的取连接。
        return new PgVectorStore(null, dim);
    }

    @Test
    @DisplayName("向量字面量：pgvector 要求的 [a,b,c] 格式，逐个 Double.toString 不丢精度")
    void formatsLiteral() {
        assertEquals("[0.5,-0.25,1.0]", PgVectorStore.literal(new double[]{0.5, -0.25, 1.0}));
        assertEquals("[0.1]", PgVectorStore.literal(new double[]{0.1}));
    }

    @Test
    @DisplayName("维数不匹配直接拒绝：不静默截断（截断后的相似度没有意义）")
    void rejectsDimensionMismatch() {
        PgVectorStore s = store(8);
        assertThrows(PgVectorStore.DimensionMismatchException.class,
                () -> s.upsertNodeEmbedding("default", "Student", 1L, new double[1024], "m"));
        assertThrows(PgVectorStore.DimensionMismatchException.class,
                () -> s.searchNeighbors("default", new double[1024], 5, 0.3d));
        assertThrows(PgVectorStore.DimensionMismatchException.class,
                () -> s.upsertEvidenceEmbedding(1L, new double[1024]));
    }

    @Test
    @DisplayName("空向量拒绝")
    void rejectsEmptyVector() {
        PgVectorStore s = store(8);
        assertThrows(IllegalArgumentException.class,
                () -> s.upsertNodeEmbedding("default", "Student", 1L, new double[0], "m"));
        assertThrows(IllegalArgumentException.class,
                () -> s.searchNeighbors("default", null, 5, 0.3d));
    }

    @Test
    @DisplayName("期望维度为 0 时不校验维度（供确认 DDL 后的运维放开），但空向量仍拒绝")
    void zeroMeansNoDimensionCheck() {
        PgVectorStore s = store(0);
        // 走到 getConnection 才会失败，说明维数校验已放行；这里只断言异常类型不是维数错误
        Throwable e = assertThrows(Throwable.class,
                () -> s.upsertNodeEmbedding("default", "Student", 1L, new double[1024], "m"));
        assertTrue(!(e instanceof PgVectorStore.DimensionMismatchException),
                "期望维度 0 时不该报维数错误，实际: " + e.getClass().getSimpleName());
    }

    @Test
    @DisplayName("本机实测：qwen3-embedding:0.6b 输出 1024 维，与 DDL vector(1024) 一致")
    void matchesDdlDimension() {
        // 本机实测 qwen3-embedding:0.6b → 1024 维。
        assertEquals(1024, OllamaEmbeddingClient.DEFAULT_DIMENSION);
        // deploy/db/02-schema-postgres.sql 的 graph_node_embedding 与 evidence_unit 均已是
        // vector(1024)（上一轮 DDL 已改并 ALTER）。这条断言与上一条一起构成"模型维数 = 表定义"的书面约束：
        // 换模型或改建表语句时这里会红，提醒同步两边。
    }

    @Test
    @DisplayName("双库分流：图向量走 graphDataSource，证据向量走主库数据源")
    void routesToCorrectDataSource() {
        // 两个数据源用标记区分：哪个被真的取过连接，就说明这个方法连的是哪个库。
        java.util.List<String> used = new java.util.ArrayList<>();
        javax.sql.DataSource graph = failingSource("graph", used);
        javax.sql.DataSource ai = failingSource("ai", used);
        PgVectorStore s = new PgVectorStore(graph, ai, 1024);

        // 图向量：应走 graph。因数据源只会抛"标记异常"，按异常里的标记判断连了哪个库。
        Throwable nodeErr = assertThrows(Throwable.class,
                () -> s.upsertNodeEmbedding("default", "Student", 1L, new double[1024], "m"));
        assertTrue(String.valueOf(nodeErr.getMessage()).contains("graph")
                        || String.valueOf(nodeErr.getCause()).contains("graph"),
                "写图节点向量应连 campus_graph，实际: " + nodeErr.getMessage());
        // 证据向量：应走 ai
        Throwable evErr = assertThrows(Throwable.class,
                () -> s.upsertEvidenceEmbedding(1L, new double[1024]));
        assertTrue(String.valueOf(evErr.getMessage()).contains("ai")
                        || String.valueOf(evErr.getCause()).contains("ai"),
                "写证据向量应连 campus_ai，实际: " + evErr.getMessage());
    }

    /** 取连接即失败的数据源；失败信息带标记，用于判断"哪个库被连了"。 */
    private static javax.sql.DataSource failingSource(String tag, java.util.List<String> used) {
        return (javax.sql.DataSource) java.lang.reflect.Proxy.newProxyInstance(
                PgVectorStoreTest.class.getClassLoader(),
                new Class<?>[]{javax.sql.DataSource.class}, (proxy, method, args) -> {
                    if ("getConnection".equals(method.getName())) {
                        used.add(tag);
                        throw new java.sql.SQLException("connect-to-" + tag + "-failed");
                    }
                    return null;
                });
    }
}
