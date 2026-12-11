package com.campus.ai.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;

/**
 * NL2SQL 审计日志（{@code campus_ai.nl2sql_log}，db §7.1）—— <b>Q-K2 全量留痕</b>。
 *
 * <p>无论成功、被四层校验拒绝、还是执行报错，都必须落一条记录：
 * 这是「安全红线可审计」的证据，也是讲解时展示安全设计的素材。</p>
 */
@Repository
public class Nl2sqlLogRepository {

    private final JdbcTemplate jdbc;

    public Nl2sqlLogRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void save(long userId, String question, String sql, boolean validated, String rejectLayer,
                     String rejectReason, long execMs, int rowCount, boolean success, String error, String modelUsed) {
        jdbc.update("INSERT INTO nl2sql_log (user_id, question, generated_sql, validated, reject_layer, reject_reason, "
                        + "exec_ms, row_count, success, error, model_used, created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                userId, truncate(question, 500), sql, validated ? 1 : 0,
                truncate(rejectLayer, 8), truncate(rejectReason, 255),
                (int) execMs, rowCount, success ? 1 : 0, truncate(error, 500), truncate(modelUsed, 64),
                Timestamp.valueOf(LocalDateTime.now()));
    }

    public Integer countToday() {
        Integer v = jdbc.queryForObject("SELECT COUNT(*) FROM nl2sql_log WHERE CAST(created_at AS DATE) = CURRENT_DATE",
                Integer.class);
        return v == null ? 0 : v;
    }

    public Integer countRejectedToday() {
        Integer v = jdbc.queryForObject("SELECT COUNT(*) FROM nl2sql_log WHERE validated=0 "
                + "AND CAST(created_at AS DATE) = CURRENT_DATE", Integer.class);
        return v == null ? 0 : v;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
