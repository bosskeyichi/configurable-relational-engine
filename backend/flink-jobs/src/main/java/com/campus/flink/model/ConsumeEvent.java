package com.campus.flink.model;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Flink 侧消费事件（与 realtime-core 的 ConsumeEvent 同构，避免跨模块依赖 Flink）。 */
public class ConsumeEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    private long studentId;
    private LocalDateTime ts;
    private BigDecimal amount;
    private long epochMillis;

    public ConsumeEvent() {
    }

    public ConsumeEvent(long studentId, LocalDateTime ts, BigDecimal amount, long epochMillis) {
        this.studentId = studentId;
        this.ts = ts;
        this.amount = amount;
        this.epochMillis = epochMillis;
    }

    public long getStudentId() {
        return studentId;
    }

    public void setStudentId(long studentId) {
        this.studentId = studentId;
    }

    public LocalDateTime getTs() {
        return ts;
    }

    public void setTs(LocalDateTime ts) {
        this.ts = ts;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public long getEpochMillis() {
        return epochMillis;
    }

    public void setEpochMillis(long epochMillis) {
        this.epochMillis = epochMillis;
    }

    /** 业务日期（Asia/Shanghai 自然日），日聚合的分组键。 */
    public String bizDate() {
        return ts.toLocalDate().toString();
    }

    @Override
    public String toString() {
        return "ConsumeEvent{" + studentId + "," + ts + "," + amount + '}';
    }
}
