package com.campus.graph.dao;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.campus.graph.domain.EventLogRow;
import com.campus.graph.engine.TenantContext;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * campus_graph.event_log 的数据访问：事件幂等的持久依据。
 *
 * <p>为什么幂等必须落库而不是只放内存：内存 LRU 进程重启就丢、多实例各算各的。
 * 只靠内存时重放测试同进程内能过，线上重启后同一条事件会写第二遍，
 * 而 attribute.delta 类的写入重复一次就是数据错误。
 *
 * <p>状态机：先占位 PENDING → 跑 effects → 回写 APPLIED/FAILED。
 * PENDING 超过 {@link #PENDING_TIMEOUT_MINUTES} 分钟视为进程崩溃残留，允许重跑；
 * APPLIED 永不重跑。
 */
@Repository
public class EventLogDao {

    private static final Logger log = LoggerFactory.getLogger(EventLogDao.class);

    /** PENDING 超时阈值：超过即视为卡死，允许同键重跑 */
    public static final int PENDING_TIMEOUT_MINUTES = 5;

    private final JdbcTemplate jdbc;

    public EventLogDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 占位。返回 true 表示本次可以执行 effects，false 表示重复事件。
     *
     * <p>并发收敛在唯一索引上：两个线程同时投同一条事件，只有一个 INSERT 成功。
     * 先占位再执行而不是先执行再插入，否则唯一约束只能在事后报错，图已经脏了。
     */
    /** 当前生效场景的配置指纹；取不到时为 null（旧数据/单测），不编造一个假指纹。 */
    private static String currentConfigDigest() {
        try {
            com.campus.graph.engine.SceneRegistry reg =
                    com.campus.graph.engine.SceneRegistryHolder.get();
            if (reg == null) return null;
            com.campus.graph.engine.SceneModel m = reg.active();
            return m == null ? null : m.configDigest();
        } catch (RuntimeException e) {
            return null;
        }
    }

    public boolean tryClaim(String eventKey, String sceneId, String eventType,
                            Instant occurredAt, String traceId) {
        // 租户进唯一键后，"重复"只在同租户内成立：租户 A 处理过的事件不该让 B 的同一条静默
        String tenant = TenantContext.get();
        try {
            /* 写入时记录当时生效场景的 configDigest：回放/重算时据此判断
             * 「同一份配置下结果是否一致」。配置改过而指纹不同，重放结果本来就不该相同，
             * 少了这一列就分不清「数据漂移」与「配置变更」。 */
            jdbc.update("INSERT INTO event_log (tenant_id, event_key, scene_id, event_type, occurred_at, "
                            + "status, trace_id, config_digest) VALUES (?,?,?,?,?,?,?,?)",
                    tenant, eventKey, sceneId, eventType,
                    occurredAt == null ? null : Timestamp.from(occurredAt), "PENDING", traceId,
                    currentConfigDigest());
            return true;
        } catch (DuplicateKeyException e) {
            // 唯一键冲突说明本租户已存在：只有当它卡在 PENDING 超时，才允许重新占位
            return reclaimStale(eventKey);
        }
    }

    /**
     * 抢占超时的 PENDING 记录。
     *
     * <p>只动 PENDING，APPLIED 与 FAILED 一律不动：FAILED 重跑会让"已知失败"的事件
     * 有机会绕过上游判断反复重试，失败判定应由上游决定是否重投。
     */
    private boolean reclaimStale(String eventKey) {
        Timestamp threshold = Timestamp.from(Instant.now().minus(PENDING_TIMEOUT_MINUTES, ChronoUnit.MINUTES));
        int updated = jdbc.update("UPDATE event_log SET status = 'PENDING', updated_at = CURRENT_TIMESTAMP "
                        + "WHERE tenant_id = ? AND event_key = ? AND status = 'PENDING' AND updated_at < ?",
                TenantContext.get(), eventKey, threshold);
        if (updated > 0) {
            log.warn("事件 {} 的 PENDING 状态超过 {} 分钟，重新占位执行", eventKey, PENDING_TIMEOUT_MINUTES);
            return true;
        }
        return false;
    }

    /** 回写终态。这里失败只记日志，不能反过来让已提交的图写入回滚。 */
    public void markApplied(String eventKey) {
        mark(eventKey, "APPLIED", null);
    }

    public void markFailed(String eventKey, String detail) {
        mark(eventKey, "FAILED", detail);
    }

    private void mark(String eventKey, String status, String detail) {
        try {
            jdbc.update("UPDATE event_log SET status = ?, detail = ?, updated_at = CURRENT_TIMESTAMP "
                    + "WHERE tenant_id = ? AND event_key = ?", status,
                    detail == null ? null : detail.substring(0, Math.min(500, detail.length())),
                    TenantContext.get(), eventKey);
        } catch (Exception e) {
            log.warn("回写事件状态失败 key={} status={}：{}", eventKey, status, e.getMessage());
        }
    }

    /** 查询某事件的当前状态；不存在返回 null。供排障与测试用。 */
    public String statusOf(String eventKey) {
        List<String> rows = jdbc.queryForList(
                "SELECT status FROM event_log WHERE tenant_id = ? AND event_key = ?",
                String.class, TenantContext.get(), eventKey);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 本租户的事件状态分布，供 /actuator 诊断。
     *
     * <p>按租户过滤：这个数字会展示在运营页面上，全校口径会让租户 A 看到租户 B 的事件量。
     */
    public Map<String, Long> statusCounts() {
        Map<String, Long> out = new java.util.LinkedHashMap<>();
        jdbc.queryForList("SELECT status, COUNT(*) AS c FROM event_log WHERE tenant_id = ? GROUP BY status",
                TenantContext.get()).forEach(row ->
                out.put(String.valueOf(row.get("status")), ((Number) row.get("c")).longValue()));
        return out;
    }

    // ------------------------------------------------------------ 只读查询（审计与回放共用）
    //
    // 这一段只加 SELECT，不动 tryClaim/reclaimStale/mark 的写路径：
    // 幂等状态机是正确性依据，审计是旁路观察，两者混在一起后出问题分不清是谁改的状态。

    /** 按窗口分页查事件；{@code status} 支持 APPLIED/FAILED/PENDING，另支持 stuck（PENDING 且超时）。 */
    public List<EventLogRow> pageEvents(String sceneId, Instant from, Instant to, String eventType,
                                        String status, int page, int size) {
        List<Object> args = new ArrayList<>();
        String where = whereClause(sceneId, from, to, eventType, status, args);
        args.add(size);
        args.add((long) Math.max(0, page - 1) * size);
        return jdbc.query("SELECT event_key, scene_id, event_type, occurred_at, status, trace_id, detail, "
                        + "created_at, updated_at FROM event_log " + where
                        + " ORDER BY id DESC LIMIT ? OFFSET ?",
                (rs, i) -> mapRow(rs), args.toArray());
    }

    /** 与 {@link #pageEvents} 同一过滤条件的总数。与分页调用放在同一个事务里由调用方保证同快照。 */
    public long countEvents(String sceneId, Instant from, Instant to, String eventType, String status) {
        List<Object> args = new ArrayList<>();
        String where = whereClause(sceneId, from, to, eventType, status, args);
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM event_log " + where, Long.class, args.toArray());
        return n == null ? 0L : n;
    }

    /**
     * 不分页地取窗口内事件，供回放扫描用。
     *
     * <p>必须带上限：回放要逐条决策，窗口开得过大时不能把整表读进内存。
     */
    public List<EventLogRow> findWindow(String sceneId, Instant from, Instant to, String eventType,
                                        String status, int limit) {
        List<Object> args = new ArrayList<>();
        String where = whereClause(sceneId, from, to, eventType, status, args);
        args.add(Math.max(1, limit));
        return jdbc.query("SELECT event_key, scene_id, event_type, occurred_at, status, trace_id, detail, "
                        + "created_at, updated_at FROM event_log " + where
                        + " ORDER BY id ASC LIMIT ?",
                (rs, i) -> mapRow(rs), args.toArray());
    }

    /** 状态分布。stuck 需要按 updated_at 分档，因此单独查，不并进 GROUP BY。 */
    public Map<String, Long> summaryCounts(String sceneId, Instant from, Instant to) {
        List<Object> args = new ArrayList<>();
        String where = whereClause(sceneId, from, to, null, null, args);
        Map<String, Long> out = new LinkedHashMap<>();
        out.put("applied", 0L);
        out.put("failed", 0L);
        out.put("pending", 0L);
        out.put("stuck", 0L);
        jdbc.queryForList("SELECT status, COUNT(*) AS c FROM event_log " + where + " GROUP BY status", args.toArray())
                .forEach(row -> {
                    String status = String.valueOf(row.get("status"));
                    long count = ((Number) row.get("c")).longValue();
                    if ("APPLIED".equals(status)) {
                        out.put("applied", count);
                    } else if ("FAILED".equals(status)) {
                        out.put("failed", count);
                    }
                });
        // PENDING 拆成"处理中"与"卡死"：两者都算 PENDING，但对运维的含义完全相反
        Timestamp threshold = Timestamp.from(Instant.now().minus(PENDING_TIMEOUT_MINUTES, ChronoUnit.MINUTES));
        // 参数顺序跟着 SQL 里 ? 的出现顺序：CASE 里的阈值在 WHERE 之前
        List<Object> pendingArgs = new ArrayList<>();
        pendingArgs.add(threshold);
        pendingArgs.addAll(args);
        jdbc.queryForList("SELECT CASE WHEN updated_at < ? THEN 'stuck' ELSE 'pending' END AS bucket, "
                        + "COUNT(*) AS c FROM event_log " + where + " AND status = 'PENDING' GROUP BY bucket",
                pendingArgs.toArray()).forEach(row ->
                out.put(String.valueOf(row.get("bucket")), ((Number) row.get("c")).longValue()));
        return out;
    }

    /** 按事件类型分组的明细，供 summary 的 byEventType 段。 */
    public List<Map<String, Object>> summaryByEventType(String sceneId, Instant from, Instant to, int limit) {
        List<Object> args = new ArrayList<>();
        String where = whereClause(sceneId, from, to, null, null, args);
        args.add(Math.max(1, limit));
        return jdbc.query("SELECT event_type, COUNT(*) AS total, "
                        + "SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END) AS failed "
                        + "FROM event_log " + where + " GROUP BY event_type ORDER BY total DESC LIMIT ?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("eventType", rs.getString("event_type"));
                    m.put("total", rs.getLong("total"));
                    m.put("failed", rs.getLong("failed"));
                    return m;
                }, args.toArray());
    }

    /**
     * 拼过滤条件。status 除三态外还接受 {@code stuck}（PENDING 且已超时），
     * 因为面板上"处理中"和"卡死"是两个可点的筛选项，不能只让前端自己再过滤。
     */
    private String whereClause(String sceneId, Instant from, Instant to, String eventType,
                               String status, List<Object> args) {
        StringBuilder sb = new StringBuilder("WHERE 1=1");
        // 租户条件是审计查询的第一道过滤，且不接受任何调用方参数覆盖：
        // 上下文由 TenantFilter 注入，控制器拿不到也不该拿到这个值（设计 §3.3）
        sb.append(" AND tenant_id = ?");
        args.add(com.campus.graph.engine.TenantContext.get());
        if (sceneId != null && !sceneId.isBlank()) {
            sb.append(" AND scene_id = ?");
            args.add(sceneId);
        }
        if (from != null) {
            sb.append(" AND created_at >= ?");
            args.add(Timestamp.from(from));
        }
        if (to != null) {
            sb.append(" AND created_at <= ?");
            args.add(Timestamp.from(to));
        }
        if (eventType != null && !eventType.isBlank()) {
            sb.append(" AND event_type = ?");
            args.add(eventType);
        }
        if (status != null && !status.isBlank()) {
            if ("STUCK".equalsIgnoreCase(status)) {
                sb.append(" AND status = 'PENDING' AND updated_at < ?");
                args.add(Timestamp.from(Instant.now().minus(PENDING_TIMEOUT_MINUTES, ChronoUnit.MINUTES)));
            } else {
                sb.append(" AND status = ?");
                args.add(status.toUpperCase(java.util.Locale.ROOT));
            }
        }
        return sb.toString();
    }

    private EventLogRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp occurredAt = rs.getTimestamp("occurred_at");
        Timestamp createdAt = rs.getTimestamp("created_at");
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        String detail = rs.getString("detail");
        return new EventLogRow(rs.getString("event_key"), rs.getString("scene_id"), rs.getString("event_type"),
                occurredAt == null ? null : occurredAt.toInstant(), rs.getString("status"),
                rs.getString("trace_id"),
                // 审计对外只给截断串：库里 512 的异常栈会把响应撑大，且不需要全量
                detail == null ? null : detail.substring(0, Math.min(200, detail.length())),
                createdAt == null ? null : createdAt.toInstant(),
                updatedAt == null ? null : updatedAt.toInstant());
    }

    /** 测试与运维辅助：清空。生产环境没有调用点。 */
    public void deleteAll() {
        jdbc.update("DELETE FROM event_log");
    }

    /**
     * 把指定的 FAILED 事件改回 PENDING，让它能被下一次重投重新占位执行（K-01 确认）。
     *
     * <p>为什么必须是一个显式动作而不是放开 {@link #reclaimStale}：那条路径会让"已知失败"
     * 的事件在没有人工决策的情况下被任意重投，失败判定就被绕过了。这里的解锁有三个边界，
     * 少一个都不安全：
     * <ol>
     *   <li>只认指定 event_key，绝不批量放开；</li>
     *   <li>只从 FAILED 出发，APPLIED 永不解锁（已提交的图写入重跑会翻倍）；</li>
     *   <li>调用方必须是内部令牌或管理员，且调用本身留审计（见 AuditOperationDao）。</li>
     * </ol>
     *
     * <p>detail 一并清空：旧的失败原因会误导下一次排障，看到"上次失败是因为 X"而实际这次失败是 Y。
     *
     * @return 是否确实解锁了一条（事件不存在或不是 FAILED 时返回 false，调用方据此报 40001）
     */
    public boolean resetFailed(String eventKey) {
        int updated = jdbc.update("UPDATE event_log SET status = 'PENDING', detail = NULL, "
                        + "updated_at = CURRENT_TIMESTAMP "
                        + "WHERE tenant_id = ? AND event_key = ? AND status = 'FAILED'",
                TenantContext.get(), eventKey);
        if (updated > 0) {
            log.info("事件 {} 已由 FAILED 解锁为 PENDING，等待重投", eventKey);
            return true;
        }
        return false;
    }

}
