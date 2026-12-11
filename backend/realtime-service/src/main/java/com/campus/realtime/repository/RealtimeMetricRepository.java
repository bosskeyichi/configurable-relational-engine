package com.campus.realtime.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;

/**
 * 实时指标快照仓储（{@code campus_realtime.realtime_metric}，db §6.4）。
 * 唯一键 {@code uk_key_time(metric_key, stat_at)} 保证同一时刻只写一行。
 */
@Repository
public class RealtimeMetricRepository {

    private final JdbcTemplate jdbc;

    public RealtimeMetricRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void upsert(String key, BigDecimal value, LocalDateTime statAt, String granularity) {
        int updated = jdbc.update("UPDATE realtime_metric SET metric_value=? WHERE metric_key=? AND stat_at=?",
                value, key, Timestamp.valueOf(statAt));
        if (updated == 0) {
            try {
                jdbc.update("INSERT INTO realtime_metric (metric_key, metric_value, stat_at, granularity) VALUES (?,?,?,?)",
                        key, value, Timestamp.valueOf(statAt), granularity);
            } catch (org.springframework.dao.DuplicateKeyException ignore) {
                jdbc.update("UPDATE realtime_metric SET metric_value=? WHERE metric_key=? AND stat_at=?",
                        value, key, Timestamp.valueOf(statAt));
            }
        }
    }

    public BigDecimal latest(String key) {
        var list = jdbc.query("SELECT metric_value FROM realtime_metric WHERE metric_key=? ORDER BY stat_at DESC LIMIT 1",
                (rs, i) -> rs.getBigDecimal("metric_value"), key);
        return list.isEmpty() ? BigDecimal.ZERO : list.get(0);
    }
}
