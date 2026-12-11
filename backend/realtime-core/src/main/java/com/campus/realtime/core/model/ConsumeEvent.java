package com.campus.realtime.core.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 一条食堂/一卡通消费事件（对应 MySQL {@code campus_data.ods_consume} 行，经 Flink CDC 进入 Kafka {@code campus.cdc.consume}）。
 *
 * <p>金额使用 {@link BigDecimal}，禁止 double —— 确认 Q-E 明确门槛为「每日合计 &lt;10.00 元，=10.00 不报」，
 * 浮点误差会直接导致误报/漏报（例如 9.999999 与 10.00 的边界）。</p>
 */
public final class ConsumeEvent {

    private final long studentId;
    private final LocalDateTime ts;
    private final BigDecimal amount;

    public ConsumeEvent(long studentId, LocalDateTime ts, BigDecimal amount) {
        if (amount == null) {
            throw new IllegalArgumentException("amount 不能为 null");
        }
        this.studentId = studentId;
        this.ts = ts;
        this.amount = amount;
    }

    public long getStudentId() {
        return studentId;
    }

    public LocalDateTime getTs() {
        return ts;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    @Override
    public String toString() {
        return "ConsumeEvent{studentId=" + studentId + ", ts=" + ts + ", amount=" + amount + '}';
    }
}
