package com.campus.realtime.repository;

import com.campus.realtime.core.risk.RiskFeatureSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/**
 * 画像特征读取（{@code campus_user.student_portrait}）。
 *
 * <p>为什么用独立的只读数据源：画像宽表在 {@code campus_user}，本服务的库是
 * {@code campus_realtime}，跨库直接 JOIN 违反「禁止跨库 JOIN」的既定原则；
 * 且风险评分是只读分析，不应该持有业务库的写权限。
 *
 * <p>为什么把 NULL 与 0 分开读：宽表里 {@code lib_gate_count30d} 的默认值是 0，
 * 但「门禁数据没采集到」与「真的 30 天没进过图书馆」是两件完全不同的事。
 * 用 {@code rs.getObject} 读原始值，NULL 就是 null，不落到 0 上。
 */
@Repository
public class PortraitFeatureDao {

    private static final Logger log = LoggerFactory.getLogger(PortraitFeatureDao.class);

    private static final String SQL = "SELECT consume_avg30d, fail_course_count, gpa, "
            + "lib_gate_count30d, login_count30d FROM student_portrait WHERE student_id = ?";

    private final JdbcTemplate readOnlyJdbc;

    public PortraitFeatureDao(@Qualifier("portraitJdbcTemplate") JdbcTemplate readOnlyJdbc) {
        this.readOnlyJdbc = readOnlyJdbc;
    }

    /**
     * 读取一名学生的画像特征。
     *
     * @return 画像存在时返回特征集（可能全部特征为空，表示宽表有行但没值）；
     *         查不到该学生或数据源不可用时返回 empty，由调用方决定如何暴露
     */
    public Optional<RiskFeatureSet> load(long studentId) {
        try {
            return readOnlyJdbc.query(SQL, rs -> {
                if (!rs.next()) {
                    return Optional.<RiskFeatureSet>empty();
                }
                return Optional.of(RiskFeatureSet.builder(studentId)
                        .consumeAvg30d(decimal(rs, "consume_avg30d"))
                        .failCourseCount(decimal(rs, "fail_course_count"))
                        .gpa(decimal(rs, "gpa"))
                        .libGateCount30d(decimal(rs, "lib_gate_count30d"))
                        .loginCount30d(decimal(rs, "login_count30d"))
                        .build());
            }, studentId);
        } catch (DataAccessException e) {
            // 画像库不可用不等于"这个人没风险"：向上层抛出空结果由服务层标注降级原因，
            // 而不是在这里吞掉并返回一个空特征集（那会被算成 UNKNOWN 而看不出是故障）
            log.error("画像宽表读取失败 studentId={} err={}", studentId, e.getMessage());
            return Optional.empty();
        }
    }

    /** 读数：SQL NULL 返回 null，不用 getBigDecimal 的 0 兜底。 */
    private static BigDecimal decimal(ResultSet rs, String column) throws SQLException {
        BigDecimal v = rs.getBigDecimal(column);
        return v;
    }
}
