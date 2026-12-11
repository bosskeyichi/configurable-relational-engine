package com.campus.ai.portrait;

import java.util.Map;

/**
 * 冷启动指标（项目负责人确认 G-04：先验/实测/混合三标记同屏并列）。
 *
 * <p>为什么必须把 {@code prior} 与 {@code observed} 都留着而不是只给 {@code effective}：
 * 只给一个数，运营会把"社群平均"当成本人实测用。三个字段并排、配合 {@code mark}，
 * 才看得出这个数有多少来自他自己——"缺数据取中性值而不记 0"是同一个道理。
 *
 * <p>{@code basis} 必填：不写清邻居数/样本量/聚合口径，事后无法复算这个数怎么来的。
 */
public record ColdStartMetric(
        String key,
        Double prior,
        Double observed,
        Double effective,
        Mark mark,
        Map<String, Object> basis,
        Confidence confidence) {

    /** 标记：这个数主要来自哪里。 */
    public enum Mark {
        /** 只用社群先验，本人无数据。 */
        PRIOR,
        /** 只用本人实测。 */
        OBSERVED,
        /** 两者加权。 */
        MIXED
    }

    public enum Confidence {
        NONE,
        LOW,
        MEDIUM,
        HIGH
    }

    public ColdStartMetric {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("指标 key 不能为空");
        }
        if (mark == null) {
            throw new IllegalArgumentException("mark 必填：缺了它前端分不清先验与实测");
        }
        if (effective == null) {
            throw new IllegalArgumentException("effective 不能为空；无依据时不应产出该指标项");
        }
        if (basis == null || basis.isEmpty()) {
            throw new IllegalArgumentException("basis 必填：不写清口径，事后无法复算");
        }
    }
}
