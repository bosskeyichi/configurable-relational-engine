package com.campus.data.dto;

import com.campus.data.entity.LakeJob;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 湖仓作业列表项（API 契约 §3.2 records）。字段名与契约一致，jobId 用 "jobName-bizDate" 组合。 */
public class JobVO {

    private String jobId;
    private String jobName;
    private String jobType;
    private String status;
    private LocalDate bizDate;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private Integer durationMs;
    private Long inputRows;
    private Long outputRows;
    private String error;
    private Integer retryCount;

    public static JobVO from(LakeJob job) {
        JobVO vo = new JobVO();
        vo.jobId = job.getJobName() + "-" + (job.getBizDate() == null ? "" : job.getBizDate());
        vo.jobName = job.getJobName();
        vo.jobType = job.getJobType();
        vo.status = job.getStatus();
        vo.bizDate = job.getBizDate();
        vo.startAt = job.getStartAt();
        vo.endAt = job.getEndAt();
        vo.durationMs = job.getDurationMs();
        vo.inputRows = job.getInputRows();
        vo.outputRows = job.getOutputRows();
        vo.error = job.getError();
        vo.retryCount = job.getRetryCount();
        return vo;
    }

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }
    public String getJobName() { return jobName; }
    public void setJobName(String jobName) { this.jobName = jobName; }
    public String getJobType() { return jobType; }
    public void setJobType(String jobType) { this.jobType = jobType; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDate getBizDate() { return bizDate; }
    public void setBizDate(LocalDate bizDate) { this.bizDate = bizDate; }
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
