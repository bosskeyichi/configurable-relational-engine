package com.campus.graph.domain;

import java.time.Instant;

/**
 * event_log 的只读行投影。审计查询与事件回放共用，避免两个调用方各自写一份查询。
 *
 * <p>刻意不含事件体：表里没有这个列，也不准备加（明文落库等于把幂等键刻意避开的敏感值再抄一份）。
 */
public record EventLogRow(String eventKey, String sceneId, String eventType,
                          Instant occurredAt, String status, String traceId,
                          String detail, Instant createdAt, Instant updatedAt) {

    /**
     * 状态判定集中在这里而不是散在调用方：回放与审计都要用同一个口径，
     * 两处各写一次字符串比较，迟早会出现"审计说 APPLIED、回放说可重放"的分叉。
     */
    public boolean applied() {
        return "APPLIED".equalsIgnoreCase(status);
    }

    public boolean failed() {
        return "FAILED".equalsIgnoreCase(status);
    }

    public boolean pending() {
        return "PENDING".equalsIgnoreCase(status);
    }
}
