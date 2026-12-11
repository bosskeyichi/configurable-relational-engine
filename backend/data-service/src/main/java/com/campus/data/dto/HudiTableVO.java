package com.campus.data.dto;

import java.time.LocalDateTime;

/** 单张湖仓表的新鲜度摘要（API 契约 §3.1 hudiTables 数组元素）。 */
public class HudiTableVO {

    private String table;
    private long rows;
    private LocalDateTime lastCommit;
    private long lagSeconds;

    public HudiTableVO() {
    }

    public HudiTableVO(String table, long rows, LocalDateTime lastCommit, long lagSeconds) {
        this.table = table;
        this.rows = rows;
        this.lastCommit = lastCommit;
        this.lagSeconds = lagSeconds;
    }

    public String getTable() { return table; }
    public void setTable(String table) { this.table = table; }
    public long getRows() { return rows; }
    public void setRows(long rows) { this.rows = rows; }
    public LocalDateTime getLastCommit() { return lastCommit; }
    public void setLastCommit(LocalDateTime lastCommit) { this.lastCommit = lastCommit; }
    public long getLagSeconds() { return lagSeconds; }
    public void setLagSeconds(long lagSeconds) { this.lagSeconds = lagSeconds; }
}
