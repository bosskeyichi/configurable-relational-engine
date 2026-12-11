package com.campus.realtime.core.risk;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一名学生的风险特征取值（来源：画像宽表 {@code student_portrait}）。
 *
 * <p>用 {@code null} 表示「该特征没有观测值」，而不是 0：宽表里 {@code lib_gate_count30d}
 * 缺省值是 0 门，但「没入馆」和「没采集到入馆数据」是两件事，前者是风险信号，后者不是。
 * 调用方从库里读出来时要区分 {@code NULL} 与 {@code 0}。
 */
public final class RiskFeatureSet {

    public static final String CONSUME_AVG30D = "consume_avg30d";
    public static final String FAIL_COURSE_COUNT = "fail_course_count";
    public static final String GPA = "gpa";
    public static final String LIB_GATE_COUNT30D = "lib_gate_count30d";
    public static final String LOGIN_COUNT30D = "login_count30d";

    private final long studentId;
    private final Map<String, BigDecimal> values;

    private RiskFeatureSet(long studentId, Map<String, BigDecimal> values) {
        this.studentId = studentId;
        this.values = values;
    }

    public static Builder builder(long studentId) {
        return new Builder(studentId);
    }

    public long studentId() {
        return studentId;
    }

    /** 特征原始值；未采集到返回 null。 */
    public BigDecimal get(String feature) {
        return values.get(feature);
    }

    public Map<String, BigDecimal> asMap() {
        return java.util.Collections.unmodifiableMap(values);
    }

    public static final class Builder {
        private final long studentId;
        private final Map<String, BigDecimal> values = new LinkedHashMap<>();

        private Builder(long studentId) {
            this.studentId = studentId;
        }

        public Builder consumeAvg30d(BigDecimal v) {
            return put(CONSUME_AVG30D, v);
        }

        public Builder failCourseCount(BigDecimal v) {
            return put(FAIL_COURSE_COUNT, v);
        }

        public Builder gpa(BigDecimal v) {
            return put(GPA, v);
        }

        public Builder libGateCount30d(BigDecimal v) {
            return put(LIB_GATE_COUNT30D, v);
        }

        public Builder loginCount30d(BigDecimal v) {
            return put(LOGIN_COUNT30D, v);
        }

        private Builder put(String feature, BigDecimal v) {
            if (v != null) {
                values.put(feature, v);
            }
            return this;
        }

        public RiskFeatureSet build() {
            return new RiskFeatureSet(studentId, new LinkedHashMap<>(values));
        }
    }
}
