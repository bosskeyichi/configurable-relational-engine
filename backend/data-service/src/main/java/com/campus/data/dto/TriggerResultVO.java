package com.campus.data.dto;

/** 手动触发作业回执（API 契约 §3.3）。accepted=false 表示拒绝，reason 说明原因。 */
public class TriggerResultVO {

    private String jobId;
    private boolean accepted;
    private String reason;

    public TriggerResultVO() {
    }

    public TriggerResultVO(String jobId, boolean accepted, String reason) {
        this.jobId = jobId;
        this.accepted = accepted;
        this.reason = reason;
    }

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }
    public boolean isAccepted() { return accepted; }
    public void setAccepted(boolean accepted) { this.accepted = accepted; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
}
