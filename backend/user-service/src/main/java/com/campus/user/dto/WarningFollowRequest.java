package com.campus.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

/**
 * 预警跟进入参（API 契约 §2.8）。
 */
public class WarningFollowRequest {

    @NotBlank(message = "remark 不能为空")
    @Size(max = 500, message = "remark 最多 500 字")
    private String remark;

    private LocalDateTime nextFollowAt;

    public String getRemark() { return remark; }
    public void setRemark(String remark) { this.remark = remark; }
    public LocalDateTime getNextFollowAt() { return nextFollowAt; }
    public void setNextFollowAt(LocalDateTime nextFollowAt) { this.nextFollowAt = nextFollowAt; }
}
