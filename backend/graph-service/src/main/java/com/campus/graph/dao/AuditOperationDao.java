package com.campus.graph.dao;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运维动作审计（audit_operation）。
 *
 * <p>为什么单独一张表而不是塞进 event_log：event_log 的每一行都参与幂等判定，
 * 往里写运维痕迹会让"这条事件是否已处理"这个判断被非业务行污染。审计与幂等必须是两件事。
 *
 * <p>为什么 dry-run 也记：预演本身就是一次对数据的探查，事后要能回答"谁在什么时候看过这个窗口"。
 */
@Repository
public class AuditOperationDao {

    private final JdbcTemplate jdbc;

    public AuditOperationDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 记一条运维动作。写入失败只记日志不抛出：审计不能反过来让已执行的动作回滚。
     *
     * @return 是否写入成功
     */
    public boolean record(String op, String sceneId, Instant windowFrom, Instant windowTo,
                          String mode, int scanned, int affected, String operator, String detail) {
        try {
            jdbc.update("INSERT INTO audit_operation "
                            + "(tenant_id, op, scene_id, window_from, window_to, mode, scanned, affected, "
                            + "operator, detail) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    com.campus.graph.engine.TenantContext.get(), op, sceneId,
                    windowFrom == null ? null : Timestamp.from(windowFrom),
                    windowTo == null ? null : Timestamp.from(windowTo),
                    mode, scanned, affected, operator,
                    detail == null ? null : detail.substring(0, Math.min(500, detail.length())));
            return true;
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(AuditOperationDao.class)
                    .warn("运维审计写入失败 op={} scene={} mode={}：{}", op, sceneId, mode, e.getMessage());
            return false;
        }
    }

    /** 本租户最近若干条审计，新在前。供排障与用例断言。 */
    public List<Map<String, Object>> recent(int limit) {
        int size = Math.max(1, Math.min(500, limit));
        return jdbc.query("SELECT tenant_id, op, scene_id, mode, scanned, affected, operator, detail, created_at "
                + "FROM audit_operation WHERE tenant_id = ? ORDER BY id DESC LIMIT " + size,
                (rs, i) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tenantId", rs.getString("tenant_id"));
            row.put("op", rs.getString("op"));
            row.put("sceneId", rs.getString("scene_id"));
            row.put("mode", rs.getString("mode"));
            row.put("scanned", rs.getInt("scanned"));
            row.put("affected", rs.getInt("affected"));
            row.put("operator", rs.getString("operator"));
            row.put("detail", rs.getString("detail"));
            row.put("createdAt", rs.getTimestamp("created_at"));
            return row;
        }, com.campus.graph.engine.TenantContext.get());
    }

    /** 测试辅助：清空。生产环境没有调用点。 */
    public void deleteAll() {
        jdbc.update("DELETE FROM audit_operation");
    }
}
