package com.campus.graph.dao;

import com.campus.graph.domain.AlgoResultRow;
import com.campus.graph.common.OptionalPersistenceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * campus_graph.algo_result / community_label / graph_sync_log 的数据访问。
 *
 * <p>这三张表是 spark 作业与 graph-service 之间的"结果契约"：
 * Spark 写、graph-service 读，字段见 docs/数据库设计.md §5.1-§5.3。
 */
@Repository
public class GraphResultDao {

    private static final Logger log = LoggerFactory.getLogger(GraphResultDao.class);

    private final JdbcTemplate jdbc;

    public GraphResultDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 覆盖式写入某算法某业务日的结果（先删后插，保证幂等 + 可复现）。
     */
    public int replaceAlgoResult(String algoType, LocalDate bizDate, List<AlgoResultRow> rows) {
        return replaceAlgoResult(algoType, bizDate, rows, currentScene());
    }

    /** 带场景的覆盖式写入：同一业务日不同场景各存一份，切场景不会互相覆盖。 */
    public int replaceAlgoResult(String algoType, LocalDate bizDate, List<AlgoResultRow> rows, String sceneId) {
        String scene = sceneId == null || sceneId.isBlank() ? "default" : sceneId;
        jdbc.update("DELETE FROM algo_result WHERE algo_type = ? AND biz_date = ? AND scene_id = ?",
                algoType, Date.valueOf(bizDate), scene);
        if (rows.isEmpty()) {
            return 0;
        }
        List<Object[]> batch = new ArrayList<>(rows.size());
        for (AlgoResultRow r : rows) {
            batch.add(new Object[]{
                    r.getAlgoType(), r.getTargetType(), r.getTargetId(), r.getLabel(),
                    r.getScore(), r.getComponentId(), r.getRankNo(), Date.valueOf(bizDate),
                    r.getAlgoVersion() == null ? "v1" : r.getAlgoVersion(), scene
            });
        }
        int[] res = jdbc.batchUpdate("INSERT INTO algo_result "
                + "(algo_type, target_type, target_id, label, score, component_id, rank_no, biz_date, algo_version, scene_id) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?)", batch);
        return res.length;
    }

    /** 取某算法最近一次业务日的结果 */
    public List<AlgoResultRow> latest(String algoType, String targetType, int limit) {
        String scene = currentScene();
        StringBuilder sql = new StringBuilder("SELECT algo_type, target_type, target_id, label, score, "
                + "component_id, rank_no, biz_date, algo_version FROM algo_result WHERE algo_type = ? AND scene_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(algoType);
        args.add(scene);
        if (targetType != null && !targetType.isBlank()) {
            sql.append(" AND target_type = ?");
            args.add(targetType);
        }
        sql.append(" AND biz_date = (SELECT MAX(biz_date) FROM algo_result WHERE algo_type = ? AND scene_id = ?)");
        args.add(algoType);
        args.add(scene);
        sql.append(" ORDER BY COALESCE(rank_no, 999999) ASC, target_id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, i) -> {
            AlgoResultRow r = new AlgoResultRow();
            r.setAlgoType(rs.getString("algo_type"));
            r.setTargetType(rs.getString("target_type"));
            r.setTargetId(rs.getLong("target_id"));
            r.setLabel(rs.getString("label"));
            double score = rs.getDouble("score");
            r.setScore(rs.wasNull() ? null : score);
            long cid = rs.getLong("component_id");
            r.setComponentId(rs.wasNull() ? null : cid);
            int rank = rs.getInt("rank_no");
            r.setRankNo(rs.wasNull() ? null : rank);
            r.setBizDate(rs.getDate("biz_date").toLocalDate());
            r.setAlgoVersion(rs.getString("algo_version"));
            return r;
        }, args.toArray());
    }

    /** LPA：取最近一次的学生社群标签 */
    public List<AlgoResultRow> latestLpa() {
        return latest("LPA", "STUDENT", 100000);
    }

    /** WCC：取最近一次连通分量（只返回跨院系组件由上层过滤） */
    public List<AlgoResultRow> latestWcc() {
        return latest("WCC", "STUDENT", 100000);
    }

    public int replaceCommunityLabel(LocalDate bizDate, List<Map<String, Object>> rows) {
        return replaceCommunityLabel(bizDate, rows, currentScene());
    }

    /** 带场景的社群汇总写入：切场景后各存各的，避免「考研党」串到企业医院。 */
    public int replaceCommunityLabel(LocalDate bizDate, List<Map<String, Object>> rows, String sceneId) {
        String scene = sceneId == null || sceneId.isBlank() ? "default" : sceneId;
        jdbc.update("DELETE FROM community_label WHERE biz_date = ? AND scene_id = ?", Date.valueOf(bizDate), scene);
        if (rows.isEmpty()) {
            return 0;
        }
        List<Object[]> batch = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            batch.add(new Object[]{
                    r.get("label"), r.get("communityId"), r.get("studentCount"),
                    r.get("avgPotential"), r.get("topDepts"), Date.valueOf(bizDate), scene
            });
        }
        int[] res = jdbc.batchUpdate("INSERT INTO community_label "
                + "(label, community_id, student_count, avg_potential, top_depts, biz_date, scene_id) VALUES (?,?,?,?,?,?,?)", batch);
        return res.length;
    }

    public List<Map<String, Object>> latestCommunities() {
        String scene = currentScene();
        return jdbc.query("SELECT label, community_id, student_count, avg_potential, top_depts, biz_date "
                + "FROM community_label WHERE scene_id = ? "
                + "AND biz_date = (SELECT MAX(biz_date) FROM community_label WHERE scene_id = ?) "
                + "ORDER BY student_count DESC", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("label", rs.getString("label"));
            m.put("communityId", rs.getLong("community_id"));
            m.put("studentCount", rs.getInt("student_count"));
            m.put("avgPotential", rs.getDouble("avg_potential"));
            m.put("topDepts", rs.getString("top_depts"));
            return m;
        }, scene, scene);
    }

    /**
     * 查询用的场景 id：优先「请求者所属场景」，其次才是全局当前场景。
     *
     * <p>为什么要分这两层：全局当前场景是运维状态（切到哪个场景给谁演示），
     * 而请求者所属场景是账号属性（企业员工就是企业的）。算法结果按 scene_id
     * 分开存，只按全局场景过滤时，企业账号登录后全局还停在 campus，
     * 于是查到了校园的课程榜——实测 1001 与 7001 都能读到 campus 的 PageRank。
     *
     * <p>管理员没有绑定场景（UserContext 里的 sceneId 为 null），回落到全局当前场景，
     * 这样「切场景」这个运维动作仍然只影响管理员自己的视角。
     *
     * <p>取不到任何场景时回落 default，保证查询不会因为空值退化成全表。
     */
    private static String currentScene() {
        /* 分库后必须与路由同源：库按 {@link SceneDbContext#shard()} 选，
         * 这里的 where 条件也必须用它。
         *
         * 否则会出现「连的是 campus 库、where 却写成 enterprise」——
         * 查出来恒为空，而看的人会以为算法没跑。反过来（路由 enterprise、
         * where 写 campus）更糟：在企业库里按 campus 过滤，同样是空。
         *
         * 未启用分库时该值与原来的取值逻辑一致（都来自 X-User-Scene / 全局场景），
         * 所以这条改动对单库部署无影响。 */
        // SceneDbContext 已经做了「请求头 → 全局激活场景 → campus」的完整回落，
        // 与库路由是同一个函数，读写口径天然一致。
        return com.campus.graph.config.SceneDbContext.shard();
    }

    /** 同步审计（docs/数据库设计.md §5.3）。sceneId 为空表示调用方未提供，落 NULL 而不是猜一个。 */
    public void logSync(String op, String nodeType, Long nodeId, int edgeCount, String source,
                        boolean success, String error) {
        logSync(op, nodeType, nodeId, edgeCount, source, null, success, error);
    }

    /**
     * 带场景的同步审计。
     *
     * <p>为什么要单开重载而不是给原方法加参数：原方法有 4 个调用点，加参数要全部改，
     * 而其中批量导入那条本身没有场景上下文（它按数据集灌图）。重载让两边都写清楚。
     *
     * <p>scene_id 是 K-04 确认补的列：之前面板只能按 node_type 推断场景并标注为推断值，
     * 而让面板显示一个"看起来精确的推断值"比不显示更糟——排障的人会拿它当事实。
     */
    public void logSync(String op, String nodeType, Long nodeId, int edgeCount, String source,
                        String sceneId, boolean success, String error) {
        try {
            jdbc.update("INSERT INTO graph_sync_log (tenant_id, op, node_type, node_id, edge_count, source, "
                            + "scene_id, success, error) VALUES (?,?,?,?,?,?,?,?,?)",
                    com.campus.graph.engine.TenantContext.currentOrDefault(),
                    op, nodeType, nodeId, edgeCount, source, sceneId, success ? 1 : 0,
                    error == null ? null : error.substring(0, Math.min(500, error.length())));
        } catch (Exception e) {
            // 审计失败不能阻断主流程
            log.warn("写 graph_sync_log 失败: {}", e.getMessage());
        }
    }

    /** 按窗口分页查同步审计；{@code op}/{@code success} 为空表示不过滤。 */
    public List<Map<String, Object>> pageSync(String sceneId, java.time.Instant from, java.time.Instant to,
                                              String op, Boolean success, int page, int size) {
        List<Object> args = new ArrayList<>();
        String where = syncWhere(sceneId, from, to, op, success, args);
        args.add(size);
        args.add((long) Math.max(0, page - 1) * size);
        return jdbc.query("SELECT id, op, node_type, node_id, edge_count, source, scene_id, success, error, "
                        + "created_at FROM graph_sync_log " + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                (rs, i) -> mapSyncRow(rs), args.toArray());
    }

    /** 与 {@link #pageSync} 同条件的总数，保证 total 与 items 同快照。 */
    public long countSync(String sceneId, java.time.Instant from, java.time.Instant to,
                          String op, Boolean success) {
        List<Object> args = new ArrayList<>();
        String where = syncWhere(sceneId, from, to, op, success, args);
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM graph_sync_log " + where, Long.class, args.toArray());
        return n == null ? 0L : n;
    }

    /** 成功/失败两组计数。重复投递不算同步失败，因此不参与这里的分母。 */
    public Map<String, Long> syncCounts(String sceneId, java.time.Instant from, java.time.Instant to) {
        List<Object> args = new ArrayList<>();
        String where = syncWhere(sceneId, from, to, null, null, args);
        Map<String, Long> out = new java.util.LinkedHashMap<>();
        out.put("success", 0L);
        out.put("failure", 0L);
        jdbc.queryForList("SELECT success, COUNT(*) AS c FROM graph_sync_log " + where + " GROUP BY success",
                args.toArray()).forEach(row -> {
                    long count = ((Number) row.get("c")).longValue();
                    if (((Number) row.get("success")).intValue() == 1) {
                        out.put("success", count);
                    } else {
                        out.put("failure", count);
                    }
                });
        return out;
    }

    /**
     * 回填历史行的 scene_id（K-04 迁移）。
     *
     * <p>按 {@code node_type} 映射而不是猜：场景配置加载期强制跨场景标签不撞车，
     * 因此一个标签只可能属于一个场景，这个映射是唯一确定的精确值，不是推断。
     * 幂等：只更新 scene_id 为空的行。
     *
     * @param labelToScene 标签 -> 场景 id
     * @return 实际更新条数
     */
    public int backfillSyncSceneIds(Map<String, String> labelToScene) {
        int updated = 0;
        for (Map.Entry<String, String> e : labelToScene.entrySet()) {
            try {
                updated += jdbc.update("UPDATE graph_sync_log SET scene_id = ? "
                        + "WHERE scene_id IS NULL AND node_type = ?", e.getValue(), e.getKey());
            } catch (Exception ex) {
                log.warn("回填 graph_sync_log.scene_id 失败 label={}：{}", e.getKey(), ex.getMessage());
            }
        }
        return updated;
    }

    private String syncWhere(String sceneId, java.time.Instant from, java.time.Instant to,
                             String op, Boolean success, List<Object> args) {
        StringBuilder sb = new StringBuilder("WHERE 1=1");
        // 租户是第一道过滤，且只从上下文取：审计查询不接受调用方传租户（设计 §3.3）
        sb.append(" AND tenant_id = ?");
        args.add(com.campus.graph.engine.TenantContext.get());
        if (sceneId != null && !sceneId.isBlank()) {
            sb.append(" AND scene_id = ?");
            args.add(sceneId);
        }
        if (from != null) {
            sb.append(" AND created_at >= ?");
            args.add(java.sql.Timestamp.from(from));
        }
        if (to != null) {
            sb.append(" AND created_at <= ?");
            args.add(java.sql.Timestamp.from(to));
        }
        if (op != null && !op.isBlank()) {
            sb.append(" AND op = ?");
            args.add(op);
        }
        if (success != null) {
            sb.append(" AND success = ?");
            args.add(success ? 1 : 0);
        }
        return sb.toString();
    }

    private Map<String, Object> mapSyncRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("op", rs.getString("op"));
        m.put("nodeType", rs.getString("node_type"));
        long nodeId = rs.getLong("node_id");
        m.put("nodeId", rs.wasNull() ? null : nodeId);
        m.put("edgeCount", rs.getInt("edge_count"));
        m.put("source", rs.getString("source"));
        m.put("sceneId", rs.getString("scene_id"));
        m.put("success", rs.getInt("success") == 1);
        m.put("error", truncate(rs.getString("error"), 200));
        java.sql.Timestamp createdAt = rs.getTimestamp("created_at");
        m.put("createdAt", createdAt == null ? null : createdAt.toInstant().toString());
        return m;
    }

    private String truncate(String text, int max) {
        return text == null ? null : text.substring(0, Math.min(max, text.length()));
    }

    /**
     * 表是否存在（lite 档没建库时用于降级提示）。
     */
    public boolean available() {
        try {
            jdbc.queryForObject("SELECT COUNT(*) FROM algo_result", Integer.class);
            return true;
        } catch (Exception e) {
            throw new OptionalPersistenceException("algo_result 表不可用：" + e.getMessage(), e);
        }
    }
}
