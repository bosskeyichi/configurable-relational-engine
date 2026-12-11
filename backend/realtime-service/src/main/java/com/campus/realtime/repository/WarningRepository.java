package com.campus.realtime.repository;

import com.campus.realtime.domain.FollowUpView;
import com.campus.realtime.domain.WarningEventRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 预警事件仓储（{@code campus_realtime.warning_event} + {@code warning_follow_up_mirror}）。
 *
 * <p><b>幂等核心</b>：{@link #insertIgnore} 依赖唯一键 {@code uk_student_date_rule(student_id, biz_date, rule_code)}
 * 做「同学生同日最多推 1 次」的最终保证（确认 Q-E）。Redis SETNX 只是第一道快筛，
 * 数据库唯一键才是不可绕过的正确性保证 —— 即使 Redis 被 flush 或双实例并发，也不会重复推送。</p>
 */
@Repository
public class WarningRepository {

    private final JdbcTemplate jdbc;

    public WarningRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final RowMapper<WarningEventRow> ROW = (rs, i) -> {
        WarningEventRow r = new WarningEventRow();
        r.setId(rs.getLong("id"));
        // student_id 对轨迹告警为 null：直接 getLong 会得到 0，读出来就成了"学生 0"
        long sid = rs.getLong("student_id");
        r.setStudentId(rs.wasNull() ? null : sid);
        r.setTenantId(rs.getString("tenant_id"));
        r.setSubjectType(rs.getString("subject_type"));
        r.setSubjectId(rs.getString("subject_id"));
        r.setBucket(rs.getString("bucket"));
        r.setStudentName(rs.getString("student_name"));
        long classId = rs.getLong("class_id");
        r.setClassId(rs.wasNull() ? null : classId);
        r.setRuleCode(rs.getString("rule_code"));
        r.setLevel(rs.getString("level"));
        r.setStatus(rs.getString("status"));
        Timestamp oa = rs.getTimestamp("occurred_at");
        r.setOccurredAt(oa == null ? null : oa.toLocalDateTime());
        Date bd = rs.getDate("biz_date");
        r.setBizDate(bd == null ? null : bd.toLocalDate());
        r.setDetailJson(rs.getString("detail_json"));
        r.setVersion(rs.getInt("version"));
        Timestamp ca = rs.getTimestamp("created_at");
        r.setCreatedAt(ca == null ? null : ca.toLocalDateTime());
        Timestamp ua = rs.getTimestamp("updated_at");
        r.setUpdatedAt(ua == null ? null : ua.toLocalDateTime());
        return r;
    };

    /**
     * 幂等插入：命中唯一键冲突时静默跳过（返回 null），绝不做 UPDATE 覆盖已有预警。
     *
     * @return 新生成的预警 id；若已存在同学生同日同规则记录则返回 null
     */
    public Long insertIgnore(WarningEventRow row) {
        // 主体与桶由调用方填好；这里再做一次兜底，避免存量调用点漏填后落到 ('','') 上互相顶掉
        String subjectType = row.getSubjectType() == null || row.getSubjectType().isBlank()
                ? "STUDENT" : row.getSubjectType();
        String subjectId = row.getSubjectId() == null || row.getSubjectId().isBlank()
                ? (row.getStudentId() == null ? "" : String.valueOf(row.getStudentId()))
                : row.getSubjectId();
        String bucket = row.getBucket() == null || row.getBucket().isBlank()
                ? "D:" + row.getBizDate() : row.getBucket();

        // 租户进唯一键后，插入必须带租户：不带就会在 DEFAULT 'default' 上互相顶掉
        String tenant = com.campus.realtime.common.TenantContext.currentOrDefault();
        String sql = "INSERT INTO warning_event (tenant_id, student_id, student_name, class_id, rule_code, "
                + "level, status, occurred_at, biz_date, subject_type, subject_id, bucket, detail_json, "
                + "version, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,0,?,?)";
        int affected;
        try {
            affected = jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, tenant);
                if (row.getStudentId() == null) {
                    ps.setNull(2, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(2, row.getStudentId());
                }
                ps.setString(3, row.getStudentName());
                if (row.getClassId() == null) {
                    ps.setNull(4, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(4, row.getClassId());
                }
                ps.setString(5, row.getRuleCode());
                ps.setString(6, row.getLevel());
                ps.setString(7, row.getStatus());
                ps.setTimestamp(8, Timestamp.valueOf(row.getOccurredAt()));
                ps.setDate(9, Date.valueOf(row.getBizDate()));
                ps.setString(10, subjectType);
                ps.setString(11, subjectId);
                ps.setString(12, bucket);
                ps.setString(13, row.getDetailJson());
                Timestamp now = Timestamp.valueOf(LocalDateTime.now());
                ps.setTimestamp(14, now);
                ps.setTimestamp(15, now);
                return ps;
            });
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 唯一键 uk_subject_bucket_rule（或保留的 uk_student_date_rule）拦下重复推送
            return null;
        }
        if (affected == 0) {
            return null;
        }
        return jdbc.queryForObject("SELECT MAX(id) FROM warning_event "
                        + "WHERE tenant_id=? AND subject_type=? AND subject_id=? AND bucket=? AND rule_code=?",
                Long.class, tenant, subjectType, subjectId, bucket, row.getRuleCode());
    }

    /**
     * 按主体查最近一条告警，供"同一主体同桶去重"的读侧校验与排障。
     *
     * @param bucket 为空表示不限桶
     */
    public List<WarningEventRow> findBySubject(String subjectType, String subjectId, String bucket) {
        StringBuilder sql = new StringBuilder("SELECT * FROM warning_event WHERE subject_type=? AND subject_id=?");
        List<Object> args = new ArrayList<>();
        args.add(subjectType);
        args.add(subjectId);
        if (bucket != null && !bucket.isBlank()) {
            sql.append(" AND bucket=?");
            args.add(bucket);
        }
        sql.append(" ORDER BY occurred_at DESC");
        return jdbc.query(sql.toString(), ROW, args.toArray());
    }

    public WarningEventRow findById(long id) {
        List<WarningEventRow> list = jdbc.query("SELECT * FROM warning_event WHERE id=?", ROW, id);
        return list.isEmpty() ? null : list.get(0);
    }

    /** 分页查询，支持 status/level/classId/studentId 过滤（数据范围由 Controller 追加 classId）。 */
    public List<WarningEventRow> page(String status, String level, Long classId, Long studentId, int offset, int size) {
        StringBuilder sql = new StringBuilder("SELECT * FROM warning_event WHERE 1=1");
        List<Object> args = new ArrayList<>();
        // 租户是第一道过滤，只从上下文取，不接受调用方参数（设计 §3.3）
        sql.append(" AND tenant_id=?");
        args.add(com.campus.realtime.common.TenantContext.get());
        if (status != null && !status.isBlank()) {
            sql.append(" AND status=?");
            args.add(status);
        }
        if (level != null && !level.isBlank()) {
            sql.append(" AND level=?");
            args.add(level);
        }
        if (classId != null) {
            sql.append(" AND class_id=?");
            args.add(classId);
        }
        if (studentId != null) {
            sql.append(" AND student_id=?");
            args.add(studentId);
        }
        sql.append(" ORDER BY occurred_at DESC LIMIT ? OFFSET ?");
        args.add(size);
        args.add(offset);
        return jdbc.query(sql.toString(), ROW, args.toArray());
    }

    public long count(String status, String level, Long classId, Long studentId) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM warning_event WHERE 1=1");
        List<Object> args = new ArrayList<>();
        sql.append(" AND tenant_id=?");
        args.add(com.campus.realtime.common.TenantContext.get());
        if (status != null && !status.isBlank()) {
            sql.append(" AND status=?");
            args.add(status);
        }
        if (level != null && !level.isBlank()) {
            sql.append(" AND level=?");
            args.add(level);
        }
        if (classId != null) {
            sql.append(" AND class_id=?");
            args.add(classId);
        }
        if (studentId != null) {
            sql.append(" AND student_id=?");
            args.add(studentId);
        }
        Long v = jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
        return v == null ? 0 : v;
    }

    /** 乐观锁状态流转：只有 version 匹配时才更新，返回受影响行数（0 = 并发冲突）。 */
    public int transit(long id, String fromStatus, String toStatus, int version) {
        return jdbc.update("UPDATE warning_event SET status=?, version=version+1, updated_at=? "
                + "WHERE id=? AND status=? AND version=?", toStatus, Timestamp.valueOf(LocalDateTime.now()),
                id, fromStatus, version);
    }

    public List<FollowUpView> listFollowUps(long warningId) {
        return jdbc.query("SELECT id, warning_id, counselor_id, remark, next_follow_at, created_at "
                        + "FROM warning_follow_up_mirror WHERE warning_id=? ORDER BY created_at DESC",
                (rs, i) -> {
                    Timestamp nf = rs.getTimestamp("next_follow_at");
                    Timestamp ca = rs.getTimestamp("created_at");
                    return new FollowUpView(rs.getLong("id"), rs.getLong("warning_id"), rs.getLong("counselor_id"),
                            rs.getString("remark"),
                            nf == null ? null : nf.toLocalDateTime(),
                            ca == null ? null : ca.toLocalDateTime());
                }, warningId);
    }

    public void insertFollowUp(long warningId, long counselorId, String remark, LocalDateTime nextFollowAt) {
        jdbc.update("INSERT INTO warning_follow_up_mirror (warning_id, counselor_id, remark, next_follow_at, created_at) "
                        + "VALUES (?,?,?,?,?)",
                warningId, counselorId, remark,
                nextFollowAt == null ? null : Timestamp.valueOf(nextFollowAt),
                Timestamp.valueOf(LocalDateTime.now()));
    }

    /** 统计当日预警数（实时指标接口用）。 */
    public long countByDate(LocalDate date) {
        Long v = jdbc.queryForObject("SELECT COUNT(*) FROM warning_event WHERE biz_date=?", Long.class, Date.valueOf(date));
        return v == null ? 0 : v;
    }
}
