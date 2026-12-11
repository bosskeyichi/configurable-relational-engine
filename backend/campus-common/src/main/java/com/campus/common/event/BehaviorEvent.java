package com.campus.common.event;

/**
 * 行为埋点事件（Kafka {@code campus.behavior.log}，至多一次）。
 */
public class BehaviorEvent {

    private long userId;
    private String action;
    private String targetType;
    private String targetId;
    private long occurredAt;
    private String traceId;

    public BehaviorEvent() {
    }

    public BehaviorEvent(long userId, String action, String targetType, String targetId, long occurredAt) {
        this.userId = userId;
        this.action = action;
        this.targetType = targetType;
        this.targetId = targetId;
        this.occurredAt = occurredAt;
    }

    public long getUserId() {
        return userId;
    }

    public void setUserId(long userId) {
        this.userId = userId;
    }

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public String getTargetType() {
        return targetType;
    }

    public void setTargetType(String targetType) {
        this.targetType = targetType;
    }

    public String getTargetId() {
        return targetId;
    }

    public void setTargetId(String targetId) {
        this.targetId = targetId;
    }

    public long getOccurredAt() {
        return occurredAt;
    }

    public void setOccurredAt(long occurredAt) {
        this.occurredAt = occurredAt;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }
}
