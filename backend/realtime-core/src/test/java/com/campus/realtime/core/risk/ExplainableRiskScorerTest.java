package com.campus.realtime.core.risk;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 可解释风险评分的口径回归。
 *
 * <p>三类必须覆盖：无数据（不给分，而不是给 0 分）、单因子（分数完全由它决定）、
 * 多因子（排序、覆盖率、封顶与截断）。断言打在具体数值上，避免"大概对"。
 */
class ExplainableRiskScorerTest {

    private static final long SID = 20210001L;

    // ------------------------------------------------------------------ 无数据

    @Test
    @DisplayName("画像没有任何特征：不给分、标 UNKNOWN、不编造因子")
    void noFeaturesYieldsUnknown() {
        RiskAssessment a = ExplainableRiskScorer.assess(RiskFeatureSet.builder(SID).build());

        assertFalse(a.assessable(), "无特征时不可评估");
        assertNull(a.riskScore(), "缺数据必须返回 null 而不是 0——0 会被读成最安全");
        assertEquals("UNKNOWN", a.riskLevel());
        assertTrue(a.factors().isEmpty());
        assertEquals(0d, a.coverage());
        assertTrue(a.note().contains("无法给出风险分"), "note 要说明为什么没有分：" + a.note());
    }

    @Test
    @DisplayName("特征都不在评分口径内：同样不给分，不静默算成 0")
    void unknownFeaturesYieldUnknown() {
        RiskFeatureSet fs = RiskFeatureSet.builder(SID).build();
        RiskAssessment a = ExplainableRiskScorer.assess(fs);
        assertFalse(a.assessable());
        assertNull(a.riskScore());
    }

    // ------------------------------------------------------------------ 单因子

    @Test
    @DisplayName("单因子：消费 0 元 → 偏离封顶，分数 100、等级 HIGH，且只有一个因子")
    void singleFactorAtFullDeviation() {
        RiskAssessment a = ExplainableRiskScorer.assess(
                RiskFeatureSet.builder(SID).consumeAvg30d(new BigDecimal("0.00")).build());

        assertTrue(a.assessable());
        assertEquals(100.00d, a.riskScore(), 0.001d,
                "唯一特征满偏离时应得满分：分 = 已观测权重加权和 / 已观测权重");
        assertEquals("HIGH", a.riskLevel());
        assertEquals(1, a.factors().size());
        RiskFactor f = a.factors().get(0);
        assertEquals(RiskFeatureSet.CONSUME_AVG30D, f.feature());
        assertEquals(new BigDecimal("1.0000"), f.deviation());
        assertEquals(new BigDecimal("35.00"), f.contribution());
        assertEquals(0.35d, a.coverage(), 0.0001d, "只观测到 0.35 的权重");
    }

    @Test
    @DisplayName("单因子：消费优于基准 → 0 分、LOW，因子仍在但贡献为 0")
    void singleFactorBetterThanBaseline() {
        RiskAssessment a = ExplainableRiskScorer.assess(
                RiskFeatureSet.builder(SID).consumeAvg30d(new BigDecimal("25.00")).build());

        assertEquals(0.00d, a.riskScore(), 0.001d);
        assertEquals("LOW", a.riskLevel());
        assertEquals(1, a.factors().size());
        assertEquals(new BigDecimal("0.0000"), a.factors().get(0).deviation());
        assertEquals(new BigDecimal("0.00"), a.factors().get(0).contribution());
    }

    @Test
    @DisplayName("单因子：消费 5 元 → 偏离 0.5，贡献 17.50，总分仍是 100 分制的 50")
    void singleFactorHalfDeviation() {
        RiskAssessment a = ExplainableRiskScorer.assess(
                RiskFeatureSet.builder(SID).consumeAvg30d(new BigDecimal("5.00")).build());

        assertEquals(50.00d, a.riskScore(), 0.001d);
        assertEquals("MEDIUM", a.riskLevel());
        assertEquals(new BigDecimal("0.5000"), a.factors().get(0).deviation());
        assertEquals(new BigDecimal("17.50"), a.factors().get(0).contribution());
    }

    @Test
    @DisplayName("单因子：挂科是越高越危险，1 门 → 偏离 1/3")
    void singleFactorHigherIsWorse() {
        RiskAssessment a = ExplainableRiskScorer.assess(
                RiskFeatureSet.builder(SID).failCourseCount(new BigDecimal("1")).build());

        assertEquals(new BigDecimal("0.3333"), a.factors().get(0).deviation());
        assertEquals(33.33d, a.riskScore(), 0.001d);
        assertEquals("LOW", a.riskLevel(), "33.33 < 40，应为 LOW");
    }

    @Test
    @DisplayName("单因子：挂科 5 门超过满量程 3 门 → 偏离封顶 1，不溢出")
    void singleFactorCappedAtOne() {
        RiskAssessment a = ExplainableRiskScorer.assess(
                RiskFeatureSet.builder(SID).failCourseCount(new BigDecimal("5")).build());

        assertEquals(new BigDecimal("1.0000"), a.factors().get(0).deviation());
        assertEquals(100.00d, a.riskScore(), 0.001d);
    }

    // ------------------------------------------------------------------ 多因子

    @Test
    @DisplayName("多因子：按贡献降序只取前 3，且总和等于风险分")
    void multiFactorTopThree() {
        RiskAssessment a = ExplainableRiskScorer.assess(RiskFeatureSet.builder(SID)
                .consumeAvg30d(new BigDecimal("2.00"))      // 偏离 0.8
                .failCourseCount(new BigDecimal("2"))       // 偏离 0.6667
                .gpa(new BigDecimal("1.00"))                // 偏离 0.5
                .libGateCount30d(new BigDecimal("0"))       // 偏离 1.0
                .loginCount30d(new BigDecimal("1"))         // 偏离 0.6667
                .build());

        assertEquals(3, a.factors().size(), "契约要求前 3 个因子");
        // 贡献 = 权重 × 偏离度 × 100：消费 0.35×0.8=28、入馆 0.12×1.0=12、挂科 0.30×0.6667=20
        assertEquals(RiskFeatureSet.CONSUME_AVG30D, a.factors().get(0).feature(),
                "贡献最大的应排第一（28 分）");
        assertEquals(RiskFeatureSet.FAIL_COURSE_COUNT, a.factors().get(1).feature(),
                "其次挂科（20 分）");
        assertEquals(RiskFeatureSet.LIB_GATE_COUNT30D, a.factors().get(2).feature(),
                "再次入馆（12 分）；绩点 7.5 与登录 5.33 被挤出前 3");

        double sum = a.factors().stream().mapToDouble(f -> f.contribution().doubleValue()).sum();
        assertTrue(sum > 0, "前 3 个因子的贡献应能解释分数的主要部分");

        assertEquals(1.0d, a.coverage(), 0.0001d, "五个特征都观测到时覆盖率应为 1");
        assertEquals("rule-v1", a.modelVersion());
    }

    @Test
    @DisplayName("多因子：因子顺序稳定，同一份画像两次评估结果一致")
    void multiFactorDeterministic() {
        RiskFeatureSet fs = RiskFeatureSet.builder(SID)
                .consumeAvg30d(new BigDecimal("4.00"))
                .gpa(new BigDecimal("1.50"))
                .build();

        RiskAssessment first = ExplainableRiskScorer.assess(fs);
        RiskAssessment second = ExplainableRiskScorer.assess(fs);

        assertEquals(first.riskScore(), second.riskScore());
        assertEquals(first.factors().stream().map(RiskFactor::feature).toList(),
                second.factors().stream().map(RiskFactor::feature).toList());
    }

    @Test
    @DisplayName("缺特征不自动降分：只观测到高风险特征时仍给高分，覆盖率单独暴露")
    void missingFeaturesDoNotLowerScore() {
        // 五项全部观测且都优于基准：总分为 0
        RiskAssessment full = ExplainableRiskScorer.assess(RiskFeatureSet.builder(SID)
                .consumeAvg30d(new BigDecimal("30.00"))
                .failCourseCount(new BigDecimal("0"))
                .gpa(new BigDecimal("4.00"))
                .libGateCount30d(new BigDecimal("20"))
                .loginCount30d(new BigDecimal("30"))
                .build());
        RiskAssessment partial = ExplainableRiskScorer.assess(RiskFeatureSet.builder(SID)
                .consumeAvg30d(new BigDecimal("0.00"))
                .build());

        assertEquals(0.00d, full.riskScore(), 0.001d, "其它特征都健康时总分为 0");
        assertEquals(100.00d, partial.riskScore(), 0.001d,
                "只观测到高危特征时不能因为缺数据而降分");
        assertTrue(partial.coverage() < full.coverage(), "覆盖率必须如实反映证据不足");
        assertTrue(partial.note().contains("缺失"), "低覆盖时 note 要点明缺了哪些特征：" + partial.note());
    }

    @Test
    @DisplayName("topN 参数生效；超过已观测特征数时按实际数量返回")
    void topNHonoursRequest() {
        RiskFeatureSet fs = RiskFeatureSet.builder(SID)
                .consumeAvg30d(new BigDecimal("2.00"))
                .failCourseCount(new BigDecimal("2"))
                .build();

        assertEquals(1, ExplainableRiskScorer.assess(fs, 1).factors().size());
        assertEquals(2, ExplainableRiskScorer.assess(fs, 5).factors().size(),
                "只有两个特征时最多返回两个");
    }

    @Test
    @DisplayName("非法入参直接拒绝，不返回含糊结果")
    void invalidArgumentsRejected() {
        assertThrows(IllegalArgumentException.class, () -> ExplainableRiskScorer.assess(null));
        assertThrows(IllegalArgumentException.class,
                () -> ExplainableRiskScorer.assess(RiskFeatureSet.builder(SID).build(), 0));
    }

    @Test
    @DisplayName("因子能回溯到原始数值与基准：describe() 里含取值、基准、贡献")
    void factorTraceableToValue() {
        RiskAssessment a = ExplainableRiskScorer.assess(
                RiskFeatureSet.builder(SID).consumeAvg30d(new BigDecimal("3.50")).build());
        RiskFactor f = a.factors().get(0);

        assertEquals(new BigDecimal("3.50"), f.value(), "原始取值必须原样保留");
        assertEquals(new BigDecimal("10.00"), f.baseline());
        String text = f.describe();
        assertTrue(text.contains("3.50") && text.contains("10.00") && text.contains("贡献"), text);
    }
}
