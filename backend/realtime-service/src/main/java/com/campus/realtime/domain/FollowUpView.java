package com.campus.realtime.domain;

import java.time.LocalDateTime;

/** 预警跟进记录视图（{@code warning_follow_up_mirror}，db §6.3）。 */
public class FollowUpView {

    private Long id;
    private Long warningId;
    private Long counselorId;
    private String remark;
    private LocalDateTime nextFollowAt;
    private LocalDateTime createdAt;

    public FollowUpView() {
    }

    public FollowUpView(Long id, Long warningId, Long counselorId, String remark,
                        LocalDateTime nextFollowAt, LocalDateTime createdAt) {
        this.id = id;
        this.warningId = warningId;
        this.counselorId = counselorId;
        this.remark = remark;
        this.nextFollowAt = nextFollowAt;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public Long getWarningId() {
        return warningId;
    }

    public Long getCounselorId() {
        return counselorId;
    }

    public String getRemark() {
        return remark;
    }

    public LocalDateTime getNextFollowAt() {
        return nextFollowAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }
}
