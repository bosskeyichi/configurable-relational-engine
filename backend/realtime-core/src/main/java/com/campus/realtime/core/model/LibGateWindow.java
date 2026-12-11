package com.campus.realtime.core.model;

import java.time.LocalDateTime;

/**
 * 图书馆入馆人数的小时窗口统计（Flink TUMBLE 1h，落 {@code campus_realtime.lib_gate_metrics}
 * 并写 Redis {@code realtime:libgate:{hour}}）。
 *
 * <p>确认 Q-E：入馆属于「实时」口径（ADR-09），接口必须带 {@code dataAsOf} 区分实时与 T+1。</p>
 */
public final class LibGateWindow {

    private final LocalDateTime windowStart;
    private final LocalDateTime windowEnd;
    private final int gateCount;
    private final LocalDateTime dataAsOf;

    public LibGateWindow(LocalDateTime windowStart, LocalDateTime windowEnd, int gateCount, LocalDateTime dataAsOf) {
        this.windowStart = windowStart;
        this.windowEnd = windowEnd;
        this.gateCount = gateCount;
        this.dataAsOf = dataAsOf;
    }

    public LocalDateTime getWindowStart() {
        return windowStart;
    }

    public LocalDateTime getWindowEnd() {
        return windowEnd;
    }

    public int getGateCount() {
        return gateCount;
    }

    public LocalDateTime getDataAsOf() {
        return dataAsOf;
    }

    @Override
    public String toString() {
        return "LibGateWindow{" + windowStart + "~" + windowEnd + ", count=" + gateCount + '}';
    }
}
