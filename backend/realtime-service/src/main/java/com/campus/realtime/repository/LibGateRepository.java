package com.campus.realtime.repository;

import com.campus.realtime.core.model.LibGateWindow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 入馆窗口统计仓储（{@code campus_realtime.lib_gate_metrics}，db §6.5）。
 * 唯一键 {@code uk_window(window_start)} 保证同一小时窗口只写一行（Flink 重复输出幂等）。
 */
@Repository
public class LibGateRepository {

    private final JdbcTemplate jdbc;

    public LibGateRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void upsert(LibGateWindow w) {
        int updated = jdbc.update("UPDATE lib_gate_metrics SET gate_count=?, window_end=? WHERE window_start=?",
                w.getGateCount(), Timestamp.valueOf(w.getWindowEnd()), Timestamp.valueOf(w.getWindowStart()));
        if (updated == 0) {
            try {
                jdbc.update("INSERT INTO lib_gate_metrics (window_start, window_end, gate_count, created_at) VALUES (?,?,?,?)",
                        Timestamp.valueOf(w.getWindowStart()), Timestamp.valueOf(w.getWindowEnd()), w.getGateCount(),
                        Timestamp.valueOf(LocalDateTime.now()));
            } catch (org.springframework.dao.DuplicateKeyException ignore) {
                jdbc.update("UPDATE lib_gate_metrics SET gate_count=?, window_end=? WHERE window_start=?",
                        w.getGateCount(), Timestamp.valueOf(w.getWindowEnd()), Timestamp.valueOf(w.getWindowStart()));
            }
        }
    }

    public List<LibGateWindow> recent(int hours) {
        return jdbc.query("SELECT window_start, window_end, gate_count FROM lib_gate_metrics "
                        + "ORDER BY window_start DESC LIMIT ?",
                (rs, i) -> new LibGateWindow(rs.getTimestamp("window_start").toLocalDateTime(),
                        rs.getTimestamp("window_end").toLocalDateTime(), rs.getInt("gate_count"),
                        LocalDateTime.now()), hours);
    }
}
