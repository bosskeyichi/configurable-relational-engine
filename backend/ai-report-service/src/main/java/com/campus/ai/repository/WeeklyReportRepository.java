package com.campus.ai.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 周报聚合数据（只读），从 8 个白名单视图取数（同样受 NL2SQL 白名单约束的相同对象）。
 *
 * <p>全部为聚合值 + {@code COALESCE} 兜底：即使某周缺数也返回 0 而不是 null，
 * 避免模型把 null 当异常描述。</p>
 */
@Repository
public class WeeklyReportRepository {

    private final JdbcTemplate jdbc;

    /** L4 只读数据源注入：画像/周报取数与 NL2SQL 共用同一个只读连接（ADR-10 第 4 层）。 */
    public WeeklyReportRepository(@org.springframework.beans.factory.annotation.Qualifier("readOnlyJdbcTemplate") JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> aggregate(LocalDate start, LocalDate end) {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            m.put("消费总额（元）", value("SELECT COALESCE(SUM(consume_total),0) FROM v_consume_daily WHERE biz_date BETWEEN ? AND ?", start, end));
            m.put("活跃学生数", value("SELECT COALESCE(SUM(student_count),0) FROM v_consume_daily WHERE biz_date BETWEEN ? AND ?", start, end));
            m.put("预警总数", value("SELECT COALESCE(SUM(warning_count),0) FROM v_warning_stats WHERE biz_date BETWEEN ? AND ?", start, end));
            m.put("已关闭预警数", value("SELECT COALESCE(SUM(closed_count),0) FROM v_warning_stats WHERE biz_date BETWEEN ? AND ?", start, end));
            m.put("借阅总量", value("SELECT COALESCE(SUM(borrow_count),0) FROM v_borrow_category"));
            m.put("在册学生数", value("SELECT COALESCE(SUM(student_count),0) FROM v_dept_stats"));
            // avg_gpa 在 campus_data 侧无数据源（原 4.0 制 GPA 无计算依据），视图内恒为 NULL，
            // AVG 出来也只是 NULL，所以改用同视图的百分制加权均分，并如实标注口径。
            m.put("全校平均分（百分制）", value("SELECT COALESCE(ROUND(AVG(score_avg_100),2),0) FROM v_dept_stats"));
        } catch (Exception e) {
            return m;
        }
        return m;
    }

    private Object value(String sql, Object... args) {
        List<Object> list = jdbc.query(sql, (rs, i) -> rs.getObject(1), args);
        return list.isEmpty() || list.get(0) == null ? 0 : list.get(0);
    }
}
