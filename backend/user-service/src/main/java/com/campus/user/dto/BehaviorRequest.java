package com.campus.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 行为埋点入参（API 契约 §2.6）。
 */
public class BehaviorRequest {

    @NotBlank(message = "action 不能为空")
    @Pattern(regexp = "^[A-Z_]{3,40}$", message = "action 必须为大写枚举值")
    private String action;

    @NotBlank(message = "targetType 不能为空")
    @Size(max = 20, message = "targetType 过长")
    private String targetType;

    @Size(max = 64, message = "targetId 过长")
    private String targetId;

    public String getAction() { return action; }
    public void setAction(String action) { this.action = action; }
    public String getTargetType() { return targetType; }
    public void setTargetType(String targetType) { this.targetType = targetType; }
    public String getTargetId() { return targetId; }
    public void setTargetId(String targetId) { this.targetId = targetId; }
}
