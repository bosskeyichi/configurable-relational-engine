package com.campus.analytics.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 导出任务仓储。只操作本服务库的 export_task 表。
 * 用 JdbcTemplate 而非 ORM：表结构简单，且避免为一张任务表引入整套映射框架。
 */
@Repository
public class ExportTaskRepository {

    private final JdbcTemplate jdbc;

    public ExportTaskRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(String taskId, String reportType, String format, String status, Long operatorId,
                       String paramsJson) {
        jdbc.update("INSERT INTO export_task (task_id, report_type, format, status, operator_id, params_json, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                taskId, reportType, format, status, operatorId, paramsJson, Timestamp.valueOf(LocalDateTime.now()));
    }

    public void markSuccess(String taskId, long fileId, String fileName, String filePath, long size, long rowCount) {
        jdbc.update("UPDATE export_task SET status=?, file_id=?, file_name=?, file_path=?, file_size=?, row_count=?, "
                        + "finished_at=? WHERE task_id=?",
                "SUCCESS", fileId, fileName, filePath, size, rowCount,
                Timestamp.valueOf(LocalDateTime.now()), taskId);
    }

    public void markFailed(String taskId, String error) {
        String msg = error == null ? null : (error.length() > 480 ? error.substring(0, 480) : error);
        jdbc.update("UPDATE export_task SET status=?, error_msg=?, finished_at=? WHERE task_id=?",
                "FAILED", msg, Timestamp.valueOf(LocalDateTime.now()), taskId);
    }

    public Map<String, Object> find(String taskId) {
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT * FROM export_task WHERE task_id = ?", taskId);
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * 统计该用户正在跑的任务数，用于 40009 并发闸门（契约：同用户并发导出 >2）。
     * 只统计近 10 分钟内的 RUNNING，避免历史残留卡死用户。
     */
    public int countRunning(Long operatorId) {
        Integer c = jdbc.queryForObject(
                "SELECT COUNT(*) FROM export_task WHERE status='RUNNING' AND operator_id = ? "
                        + "AND created_at > ?",
                Integer.class, operatorId, Timestamp.valueOf(LocalDateTime.now().minusMinutes(10)));
        return c == null ? 0 : c;
    }
}
