package com.campus.realtime.core.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 某学生某个自然日的消费合计（Flink 日窗口聚合结果）。
 *
 * <p><b>无消费必须计 0.00 并参与判定</b>（确认 Q-E）：若学生在某天完全没有刷卡记录，
 * 聚合侧不会产出该 {@code LocalDate} 的行，因此判定时使用 {@link #ZERO} 补齐，绝不能「跳过缺失日」。</p>
 */
public final class DailyConsume {

    private final long studentId;
    private final LocalDate bizDate;
    private final BigDecimal total;
    private final int orderCount;

    public DailyConsume(long studentId, LocalDate bizDate, BigDecimal total, int orderCount) {
        if (bizDate == null) {
            throw new IllegalArgumentException("bizDate 不能为 null");
        }
        this.studentId = studentId;
        this.bizDate = bizDate;
        this.total = total == null ? BigDecimal.ZERO : total;
        this.orderCount = orderCount;
    }

    /** 无消费日的补零对象（金额 0.00，笔数 0），用于「无消费计 0 并计入」口径。 */
    public static DailyConsume zeroOf(long studentId, LocalDate bizDate) {
        return new DailyConsume(studentId, bizDate, BigDecimal.ZERO, 0);
    }

    public long getStudentId() {
        return studentId;
    }

    public LocalDate getBizDate() {
        return bizDate;
    }

    public BigDecimal getTotal() {
        return total;
    }

    public int getOrderCount() {
        return orderCount;
    }

    public DailyConsume plus(BigDecimal amount, int orders) {
        return new DailyConsume(studentId, bizDate, total.add(amount), orderCount + orders);
    }

    @Override
    public String toString() {
        return "DailyConsume{" + bizDate + " total=" + total.toPlainString() + ", orders=" + orderCount + '}';
    }
}
