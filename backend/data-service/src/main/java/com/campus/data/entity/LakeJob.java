package com.campus.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 湖仓作业元数据（数据库设计 §4.12）。Spark/Flink 作业运行时写入，本服务只读 + 触发。
 */
@TableName("lake_job")
public class LakeJob {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String jobName;
    private String jobType;
    private LocalDate bizDate;
    private String status;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private Integer durationMs;
    private Long inputRows;
    private Long outputRows;
    private String error;
    private Integer retryCount;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getJobName() { return jobName; }
    public void setJobName(String jobName) { this.jobName = jobName; }
    public String getJobType() { return jobType; }
    public void setJobType(String jobType) { this.jobType = jobType; }
    public LocalDate getBizDate() { return bizDate; }
    public void setBizDate(LocalDate bizDate) { this.bizDate = bizDate; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getStartAt() { return startAt; }
    public void setStartAt(LocalDateTime startAt) { this.startAt = startAt; }
    public LocalDateTime getEndAt() { return endAt; }
    public void setEndAt(LocalDateTime endAt) { this.endAt = endAt; }
    public Integer getDurationMs() { return durationMs; }
    public void setDurationMs(Integer durationMs) { this.durationMs = durationMs; }
    public Long getInputRows() { return inputRows; }
    public void setInputRows(Long inputRows) { this.inputRows = inputRows; }
    public Long getOutputRows() { return outputRows; }
    public void setOutputRows(Long outputRows) { this.outputRows = outputRows; }
    public String getError() { return error; }
    public void setError(String error) { this.error = error; }
    public Integer getRetryCount() { return retryCount; }
    public void setRetryCount(Integer retryCount) { this.retryCount = retryCount; }
}
