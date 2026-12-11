package com.campus.realtime.core.rule;

import com.campus.realtime.core.model.WarningLevel;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

/**
 * 判定命中后的预警候选（落 MySQL {@code warning_event} + 发 Kafka {@code campus.warning.event}）。
 */
public final class WarningCandidate {

    private final long studentId;
    private final String ruleCode;
    private final WarningLevel level;
    private final LocalDate bizDate;
    private final LocalDateTime occurredAt;
    private final List<LocalDate> days;
    private final List<BigDecimal> amounts;

    public WarningCandidate(long studentId, String ruleCode, WarningLevel level, LocalDate bizDate,
                            LocalDateTime occurredAt, List<LocalDate> days, List<BigDecimal> amounts) {
        this.studentId = studentId;
        this.ruleCode = ruleCode;
        this.level = level;
        this.bizDate = bizDate;
        this.occurredAt = occurredAt;
        this.days = Collections.unmodifiableList(days);
        this.amounts = Collections.unmodifiableList(amounts);
    }

    public long getStudentId() {
        return studentId;
    }

    public String getRuleCode() {
        return ruleCode;
    }

    public WarningLevel getLevel() {
        return level;
    }

    /** 业务日期（= 判定当日），与 student_id + rule_code 组成数据库唯一键，保证「同学生同日最多推 1 次」。 */
    public LocalDate getBizDate() {
        return bizDate;
    }

    public LocalDateTime getOccurredAt() {
        return occurredAt;
    }

    public List<LocalDate> getDays() {
        return days;
    }

    public List<BigDecimal> getAmounts() {
        return amounts;
    }

    /** Redis 去重键：{@code warning:dedup:{studentId}:{date}:{rule}}（docs/数据库设计.md §13，TTL 25h）。 */
    public String dedupKey() {
        return "warning:dedup:" + studentId + ":" + bizDate + ":" + ruleCode;
    }

    /** 明细 JSON，与 API 契约 §5.1 的 {@code detail} 字段一致：{"days":[],"amounts":[]}。 */
    public String toDetailJson() {
        StringBuilder sb = new StringBuilder("{\"days\":[");
        for (int i = 0; i < days.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(days.get(i)).append('"');
        }
        sb.append("],\"amounts\":[");
        for (int i = 0; i < amounts.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(amounts.get(i).toPlainString()).append('"');
        }
        sb.append("]}");
        return sb.toString();
    }

    @Override
    public String toString() {
        return "WarningCandidate{studentId=" + studentId + ", rule=" + ruleCode + ", bizDate=" + bizDate
                + ", amounts=" + amounts + '}';
    }
}
