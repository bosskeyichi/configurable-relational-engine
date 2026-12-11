package com.campus.realtime.core.risk;

import java.math.BigDecimal;

/**
 * 一个风险贡献因子。
 *
 * <p>存在的理由：预警不能只说「高风险」，必须能回答「凭什么」。每个因子都带着原始取值、
 * 参照基准与算出来的贡献值，使用者可以逐项复核这条评分是不是编出来的。
 *
 * @param feature      特征名，与画像宽表列名对齐（如 {@code consume_avg30d}）
 * @param label        面向使用者的中文名
 * @param value        该学生的原始取值；特征缺失时为 null（缺失不等于健康，见 {@link ExplainableRiskScorer}）
 * @param baseline     参照基准（健康侧阈值）
 * @param deviation    归一化偏离度 0–1，0 表示处于或优于基准
 * @param contribution 折算到风险分上的贡献（百分点，0–100 口径）
 * @param weight       该特征在模型中的权重
 */
public record RiskFactor(String feature, String label, BigDecimal value, BigDecimal baseline,
                         BigDecimal deviation, BigDecimal contribution, BigDecimal weight) {

    /** 明细里展示的一行文字，便于人工核对「这个分是怎么来的」。 */
    public String describe() {
        return label + "=" + (value == null ? "缺失" : value.toPlainString())
                + "（基准 " + baseline.toPlainString() + "，偏离 " + deviation.toPlainString()
                + "，贡献 " + contribution.toPlainString() + " 分）";
    }
}
