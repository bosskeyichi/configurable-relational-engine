package com.campus.ai.evidence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * pgvector 存取层（§104 E2-4 附加③：图节点向量/边时序/asOf 快照/EvidenceUnit 同库）。
 *
 * <h3>为什么 SQL 全部集中在这一个类</h3>
 * pgvector 的向量字面量写法（{@code '[0.1,0.2,...]'}）、距离算子（{@code <=>} 余弦）、
 * 以及 {@code ON CONFLICT} 的 upsert 语义都只在这里出现一次。散到多个 DAO 里，
 * 某天换算子（余弦换内积）就得逐处改，漏一处就出现两套排序口径而两边都"看起来对"。
 *
 * <h3>维度不一致的已知事实（必须写清楚，不能糊过去）</h3>
 * {@code deploy/db/02-schema-postgres.sql} 里 {@code graph_node_embedding.embedding} 与
 * {@code evidence_unit.embedding} 建的是 {@code vector(8)}，而本机嵌入模型
 * {@code qwen3-embedding:0.6b} 实测输出 <b>1024</b> 维。两者不匹配，写入会直接报维度错误。
 * 本类不做静默截断（截断后的向量相似度没有意义），而是在写入前显式校验并抛出
 * {@link DimensionMismatchException}。建表语句改成 {@code vector(1024)} 属于 DDL 变更，
 * 不在本任务范围内，已作为未完成项如实标注。
 *
 * <h3>为什么不做连接池</h3>
 * 复用调用方注入的 {@link DataSource}（ai-service 已有主库数据源）。本类只管 SQL，
 * 不管连接生命周期——那属于基础设施层，混进来会让"这条 SQL 对不对"没法单独验。
 */
public class PgVectorStore {

    private static final Logger log = LoggerFactory.getLogger(PgVectorStore.class);

    /** 期望维度。0 表示不校验（由调用方在确认 DDL 已改后显式放开）。 */
    private final int expectedDimension;

    /**
     * 图节点向量所在库（{@code campus_graph.graph_node_embedding}）。
     *
     * <h3>为什么必须两个数据源</h3>
     * {@code graph_node_embedding} 由 {@code deploy/db/02-schema-postgres.sql} 的
     * {@code campus_graph} 段创建，而 {@code evidence_unit} 在 {@code campus_ai} 段。
     * 两个表在两个库，单数据源只能连其中一个——用 campus_ai 的连接去写
     * {@code graph_node_embedding} 会直接报"关系不存在"，反之亦然。
     * 这不是配置疏漏：图向量归图库存，证据向量归 AI 库存，是分库设计的必然结果。
     *
     * <h3>为什么保留单参构造</h3>
     * 只涉及一张表的场景（单测、只用证据向量的调用方）不必配第二个连接。
     * 单参构造时两个库指向同一个连接，行为与改造前一致。
     */
    private final DataSource graphDataSource;

    /** 证据向量所在库（{@code campus_ai.evidence_unit}）。 */
    private final DataSource dataSource;

    /** 单库模式：两张表在同一个库里（单测、lite 档）。 */
    public PgVectorStore(DataSource dataSource, int expectedDimension) {
        this(dataSource, dataSource, expectedDimension);
    }

    /**
     * 双库模式：图向量与证据向量分属两个库。
     *
     * @param graphDataSource {@code campus_graph} 的连接，写 {@code graph_node_embedding}
     * @param dataSource      {@code campus_ai} 的连接，写 {@code evidence_unit}
     */
    public PgVectorStore(DataSource graphDataSource, DataSource dataSource, int expectedDimension) {
        this.graphDataSource = graphDataSource;
        this.dataSource = dataSource;
        this.expectedDimension = expectedDimension;
    }

    /**
     * 写入/更新一个图节点向量。
     *
     * <p>用 {@code ON CONFLICT ... DO UPDATE} 而不是先查后写：并发下"查到没有→插入"之间存在窗口，
     * 两个进程同时插会撞主键；upsert 让数据库自己保证幂等，重算向量也天然覆盖。
     */
    public void upsertNodeEmbedding(String tenantId, String nodeType, long nodeId,
                                    double[] vector, String model) {
        checkDimension(vector, "graph_node_embedding");
        String sql = "INSERT INTO graph_node_embedding (tenant_id, node_type, node_id, embedding, model, updated_at) "
                + "VALUES (?, ?, ?, CAST(? AS vector), ?, CURRENT_TIMESTAMP) "
                + "ON CONFLICT (tenant_id, node_type, node_id) "
                + "DO UPDATE SET embedding = EXCLUDED.embedding, model = EXCLUDED.model, updated_at = CURRENT_TIMESTAMP";
        try (Connection c = graphDataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, tenantId == null ? "default" : tenantId);
            ps.setString(2, nodeType);
            ps.setLong(3, nodeId);
            ps.setString(4, literal(vector));
            ps.setString(5, model);
            ps.executeUpdate();
        } catch (java.sql.SQLException e) {
            throw new VectorStoreException("写节点向量失败 " + nodeType + "/" + nodeId + ": " + e.getMessage(), e);
        }
    }

    /**
     * 语义邻居召回（按余弦距离升序）。
     *
     * <p>{@code <=>} 返回的是余弦<b>距离</b>（1 - 相似度），越小越像。这里在 SQL 里就转成相似度，
     * 免得调用方拿到距离再自己减——两处各减一次是很常见的错。
     * 租户条件写在 WHERE 里而不是靠上层筛结果：漏写会让 A 租户召回 B 租户的节点。
     */
    public List<SemanticHit> searchNeighbors(String tenantId, double[] query, int topK, double minScore) {
        checkDimension(query, "graph_node_embedding");
        String sql = "SELECT node_type, node_id, 1 - (embedding <=> CAST(? AS vector)) AS score "
                + "FROM graph_node_embedding "
                + "WHERE tenant_id = ? AND 1 - (embedding <=> CAST(? AS vector)) >= ? "
                + "ORDER BY embedding <=> CAST(? AS vector) "
                + "LIMIT ?";
        List<SemanticHit> out = new ArrayList<>();
        try (Connection c = graphDataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            String lit = literal(query);
            ps.setString(1, lit);
            ps.setString(2, tenantId == null ? "default" : tenantId);
            ps.setString(3, lit);
            ps.setDouble(4, minScore);
            ps.setString(5, lit);
            ps.setInt(6, topK);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new SemanticHit(rs.getString("node_type"), rs.getLong("node_id"), rs.getDouble("score")));
                }
            }
        } catch (java.sql.SQLException e) {
            throw new VectorStoreException("语义邻居召回失败: " + e.getMessage(), e);
        }
        return out;
    }

    /** 写入一条证据单元的向量。 */
    public void upsertEvidenceEmbedding(long evidenceId, double[] vector) {
        checkDimension(vector, "evidence_unit");
        String sql = "UPDATE evidence_unit SET embedding = CAST(? AS vector) WHERE id = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, literal(vector));
            ps.setLong(2, evidenceId);
            int n = ps.executeUpdate();
            if (n == 0) {
                throw new VectorStoreException("证据 " + evidenceId + " 不存在，无法回写向量", null);
            }
        } catch (java.sql.SQLException e) {
            throw new VectorStoreException("写证据向量失败 " + evidenceId + ": " + e.getMessage(), e);
        }
    }

    /** 向量字面量：{@code [0.1,0.2,...]}。用 Double.toString 保证可逆，不做精度截断。 */
    static String literal(double[] vector) {
        StringBuilder sb = new StringBuilder(vector.length * 12 + 2);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        sb.append(']');
        return sb.toString();
    }

    private void checkDimension(double[] vector, String table) {
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("向量为空，不能写 " + table);
        }
        if (expectedDimension > 0 && vector.length != expectedDimension) {
            throw new DimensionMismatchException("向量维数 " + vector.length + " 与 " + table
                    + " 的维度 " + expectedDimension + " 不一致；不静默截断（截断后的相似度没有意义）");
        }
    }

    /** 召回结果：哪个节点、像到什么程度。 */
    public record SemanticHit(String nodeType, long nodeId, double score) {
    }

    /**
     * 供诊断：表里现有多少条向量。
     *
     * <p>两张表分属两个库（{@code campus_graph} / {@code campus_ai}），
     * 所以连接也分开取。用一个连接数两张表，另一张必然报"关系不存在"并被记成 -1，
     * 那会让"表是空的"与"库连错了"看起来一样。
     */
    public Map<String, Integer> counts() {
        Map<String, Integer> out = new LinkedHashMap<>();
        out.put("graph_node_embedding", countOf("SELECT COUNT(*) FROM graph_node_embedding"));
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM evidence_unit");
             ResultSet rs = ps.executeQuery()) {
            out.put("evidence_unit", rs.next() ? rs.getInt(1) : 0);
        } catch (java.sql.SQLException e) {
            log.debug("统计 evidence_unit 失败: {}", e.getMessage());
            out.put("evidence_unit", -1);
        }
        return out;
    }

    /**
     * 按租户与节点类型统计条数与维数分布。
     *
     * <h3>为什么需要"维数分布"而不是只看条数</h3>
     * 条数对得上不代表向量可用：一张表里同时存在 8 维与 1024 维的历史行时，
     * 条数看起来正常、召回却会因维数不一致直接报错。上一轮 vector(8)/vector(1024)
     * 就是这样躲过了单测——单测不查真实表的维数分布。
     * 这里把 {@code vector_dims(embedding)} 的分布查出来，回填前后各取一次即可对照。
     *
     * <p>返回结构：{@code total} / {@code byType} / {@code byTenant} / {@code dims}。
     * 查询失败不抛（诊断信息不该让主流程失败），用 {@code -1} 或空 Map 表示未取到。
     */
    public Map<String, Object> distribution() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", countOf("SELECT COUNT(*) FROM graph_node_embedding"));
        Map<String, Integer> byType = new LinkedHashMap<>();
        Map<String, Integer> byTenant = new LinkedHashMap<>();
        Map<String, Integer> dims = new LinkedHashMap<>();
        // 图向量在 campus_graph：用 graphDataSource 而不是主库连接。
        try (Connection c = graphDataSource.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT node_type, COUNT(*) FROM graph_node_embedding GROUP BY node_type ORDER BY 1");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    byType.put(rs.getString(1), rs.getInt(2));
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT tenant_id, COUNT(*) FROM graph_node_embedding GROUP BY tenant_id ORDER BY 1");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    byTenant.put(rs.getString(1), rs.getInt(2));
                }
            }
            // vector_dims 是 pgvector 提供的函数；表为空时返回空 Map，不是错误。
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT vector_dims(embedding) AS d, COUNT(*) FROM graph_node_embedding GROUP BY d ORDER BY d");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dims.put(String.valueOf(rs.getInt(1)), rs.getInt(2));
                }
            }
        } catch (java.sql.SQLException e) {
            log.debug("统计向量分布失败: {}", e.getMessage());
            out.put("error", e.getMessage());
        }
        out.put("byType", byType);
        out.put("byTenant", byTenant);
        out.put("dims", dims);
        return out;
    }

    /** 实际列类型，用于核对 DDL 与运行时是否一致。 */
    public String columnType() {
        try (Connection c = graphDataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT format_type(atttypid, atttypmod) FROM pg_attribute "
                             + "WHERE attrelid = 'graph_node_embedding'::regclass AND attname = 'embedding'");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getString(1) : "unknown";
        } catch (java.sql.SQLException e) {
            log.debug("读取 embedding 列类型失败: {}", e.getMessage());
            return "error: " + e.getMessage();
        }
    }

    /** 图表的计数走 graphDataSource；证据表的计数走主库，由 {@link #counts()} 分开处理。 */
    private int countOf(String sql) {
        try (Connection c = graphDataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (java.sql.SQLException e) {
            log.debug("统计失败: {}", e.getMessage());
            return -1;
        }
    }

    /** 存储层故障。 */
    public static class VectorStoreException extends RuntimeException {
        public VectorStoreException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 维数不一致（DDL 与嵌入模型不匹配时最先在这里暴露）。 */
    public static class DimensionMismatchException extends IllegalArgumentException {
        public DimensionMismatchException(String message) {
            super(message);
        }
    }
}
