package com.campus.ai.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 画像读取与报告缓存（{@code campus_user.v_student_portrait} 只读 + {@code campus_ai.portrait_report}）。
 *
 * <p>注意：本服务<b>只读</b>业务库，画像由 Spark 批处理产出（ADR-09 T+1），
 * 本服务不做任何计算，只负责展示与叙事。</p>
 */
@Repository
public class PortraitRepository {

    private final JdbcTemplate jdbc;
    private final JdbcTemplate writeJdbc;

    /** L4 只读数据源注入：画像/周报取数与 NL2SQL 共用同一个只读连接（ADR-10 第 4 层）。 */
    public PortraitRepository(@org.springframework.beans.factory.annotation.Qualifier("readOnlyJdbcTemplate") JdbcTemplate jdbc,
                              @org.springframework.beans.factory.annotation.Qualifier("jdbcTemplate") JdbcTemplate writeJdbc) {
        this.jdbc = jdbc;
        this.writeJdbc = writeJdbc;
    }

    /** 读取画像指标；无数据返回 null（接口转 60004 画像未就绪）。 */
    public Map<String, Object> findPortrait(long studentId) {
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT student_id, name, dept_name, major_name, class_name, grade, interest_tags, "
                        + "activity_level, potential_score, community_label, fail_course_count, gpa, "
                        + "consume_avg_30d, borrow_count_90d, data_as_of "
                        + "FROM v_student_portrait WHERE student_id = ?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("studentId", rs.getLong("student_id"));
                    m.put("name", rs.getString("name"));
                    m.put("deptName", rs.getString("dept_name"));
                    m.put("majorName", rs.getString("major_name"));
                    m.put("className", rs.getString("class_name"));
                    m.put("grade", rs.getInt("grade"));
                    m.put("interestTags", rs.getString("interest_tags"));
                    m.put("activityLevel", rs.getString("activity_level"));
                    m.put("potentialScore", rs.getBigDecimal("potential_score"));
                    m.put("communityLabel", rs.getString("community_label"));
                    m.put("failCourseCount", rs.getInt("fail_course_count"));
                    m.put("gpa", rs.getBigDecimal("gpa"));
                    m.put("consumeAvg30d", rs.getBigDecimal("consume_avg_30d"));
                    m.put("borrowCount90d", rs.getInt("borrow_count_90d"));
                    Timestamp asOf = rs.getTimestamp("data_as_of");
                    m.put("dataAsOf", asOf == null ? "" : asOf.toLocalDateTime().toString().replace('T', ' '));
                    return m;
                }, studentId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 报告缓存落库（db §7.2）。失败不影响主流程。 */
    public void saveReport(long studentId, String summary, List<String> highlights, List<String> suggestions,
                           Map<String, Object> snapshot, String dataAsOf, String disclaimer, String modelUsed) {
        try {
            writeJdbc.update("INSERT INTO portrait_report (student_id, summary, highlights_json, suggestions_json, "
                            + "metrics_snapshot_json, data_as_of, disclaimer, model_used, created_at) VALUES (?,?,?,?,?,?,?,?,?)",
                    studentId, summary, toJsonArray(highlights), toJsonArray(suggestions), toJsonMap(snapshot),
                    dataAsOf, disclaimer, modelUsed, Timestamp.valueOf(LocalDateTime.now()));
        } catch (Exception ignore) {
            // 缓存写入失败不影响接口返回
        }
    }

    private static String toJsonArray(List<String> list) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(escape(list.get(i))).append('"');
        }
        return sb.append(']').toString();
    }

    private static String toJsonMap(Map<String, Object> map) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : map.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(escape(e.getKey())).append("\":");
            Object v = e.getValue();
            if (v == null) {
                sb.append("null");
            } else if (v instanceof Number) {
                sb.append(v);
            } else {
                sb.append('"').append(escape(String.valueOf(v))).append('"');
            }
        }
        return sb.append('}').toString();
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
