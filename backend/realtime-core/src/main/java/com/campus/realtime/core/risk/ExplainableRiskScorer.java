package com.campus.realtime.core.risk;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 可解释风险评分：把画像特征折算成 0–100 风险分，并给出前 N 个贡献因子。
 *
 * <h3>评分口径（rule-v1）</h3>
 * <ol>
 *   <li>每个特征算偏离度 {@code deviation ∈ [0,1]}：越过基准后按满量程线性归一，
 *       到达满量程封顶为 1。取值优于基准时为 0，不会产生负贡献（负贡献会让"身体好"
 *       抵消"挂科"，把两类无关风险混在一起）。</li>
 *   <li>贡献 = 权重 × 偏离度 × 100（百分点口径，全部因子的贡献之和即风险分）。</li>
 *   <li>风险分 = 已观测因子贡献之和 ÷ 已观测特征权重之和。
 *       除以已观测权重而不是总权重：缺一个特征不该自动降分，否则数据越缺、分越低，
 *       正好与"缺数据的人更该被关注"相反。代价是分数可比性依赖覆盖率，
 *       因此 {@link RiskAssessment#coverage()} 单独返回，低覆盖时 note 会点明。</li>
 * </ol>
 *
 * <p>本类是纯函数，不依赖 Spring 与数据库，边界可被 JUnit 逐条钉住。
 */
public final class ExplainableRiskScorer {

    /** 默认返回的因子个数（契约要求前 3 个）。 */
    public static final int DEFAULT_TOP_N = 3;

    private ExplainableRiskScorer() {
    }

    public static RiskAssessment assess(RiskFeatureSet features) {
        return assess(features, DEFAULT_TOP_N);
    }

    /**
     * @param topN 返回的因子个数，必须 ≥1；超出已观测特征数时按实际数量返回
     */
    public static RiskAssessment assess(RiskFeatureSet features, int topN) {
        if (features == null) {
            throw new IllegalArgumentException("features 不能为 null");
        }
        if (topN < 1) {
            throw new IllegalArgumentException("topN 必须 ≥1");
        }
        Map<String, BigDecimal> values = features.asMap();
        if (values.isEmpty()) {
            return RiskAssessment.notAssessable(features.studentId(), RiskModelConfig.MODEL_VERSION,
                    "画像无任何可用特征，无法给出风险分（不是 0 分：缺数据不等于健康）");
        }

        List<RiskFactor> all = new ArrayList<>();
        BigDecimal observedWeight = BigDecimal.ZERO;
        BigDecimal weightedDeviation = BigDecimal.ZERO;

        for (Map.Entry<String, BigDecimal> e : values.entrySet()) {
            String feature = e.getKey();
            BigDecimal weight = RiskModelConfig.weight(feature);
            if (weight.signum() == 0) {
                // 未知特征不参与评分：静默计入会让权重口径悄悄漂移
                continue;
            }
            BigDecimal deviation = deviationOf(feature, e.getValue());
            BigDecimal contribution = weight.multiply(deviation)
                    .multiply(BigDecimal.valueOf(100))
                    .setScale(2, RoundingMode.HALF_UP);
            all.add(new RiskFactor(feature, RiskModelConfig.label(feature), e.getValue(),
                    RiskModelConfig.baseline(feature), deviation, contribution, weight));
            observedWeight = observedWeight.add(weight);
            weightedDeviation = weightedDeviation.add(weight.multiply(deviation));
        }

        if (observedWeight.signum() == 0) {
            return RiskAssessment.notAssessable(features.studentId(), RiskModelConfig.MODEL_VERSION,
                    "画像里的特征都不在评分口径内，无法给出风险分");
        }

        double score = weightedDeviation
                .divide(observedWeight, 6, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100))
                .doubleValue();
        score = Math.max(0d, Math.min(100d, score));

        List<RiskFactor> top = all.stream()
                // 贡献相同按特征名排序：同一份画像每次算出的因子顺序必须一致，
                // 否则前端展示与人工复核会看到"同样的分数换了三个理由"
                .sorted(Comparator.comparing(RiskFactor::contribution).reversed()
                        .thenComparing(RiskFactor::feature))
                .limit(Math.min(topN, all.size()))
                .toList();

        double coverage = observedWeight
                .divide(totalWeight(), 4, RoundingMode.HALF_UP)
                .doubleValue();
        String note = buildNote(features, coverage);

        return new RiskAssessment(features.studentId(),
                BigDecimal.valueOf(score).setScale(2, RoundingMode.HALF_UP).doubleValue(),
                RiskModelConfig.levelOf(score), true, coverage, top,
                RiskModelConfig.MODEL_VERSION, note);
    }

    /** 全部特征权重之和，用于算覆盖率。 */
    public static BigDecimal totalWeight() {
        return RiskModelConfig.weights().values().stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * 单特征偏离度。
     *
     * <p>「越高越危险」的特征（挂科门数）直接用 {@code (value - baseline) / fullScale}；
     * 其余按 {@code (baseline - value) / fullScale}。两者都在 0 处截断、1 处封顶。
     */
    static BigDecimal deviationOf(String feature, BigDecimal value) {
        BigDecimal baseline = RiskModelConfig.baseline(feature);
        BigDecimal fullScale = RiskModelConfig.fullScale(feature);
        if (baseline == null || fullScale == null || fullScale.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal gap = RiskModelConfig.higherIsWorse(feature)
                ? value.subtract(baseline)
                : baseline.subtract(value);
        if (gap.signum() <= 0) {
            return BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        }
        BigDecimal deviation = gap.divide(fullScale, 4, RoundingMode.HALF_UP);
        return deviation.compareTo(BigDecimal.ONE) > 0
                ? BigDecimal.ONE.setScale(4, RoundingMode.HALF_UP) : deviation;
    }

    private static String buildNote(RiskFeatureSet features, double coverage) {
        StringBuilder sb = new StringBuilder();
        sb.append("规则评分（").append(RiskModelConfig.MODEL_VERSION)
                .append("）：权重为人工先验，非训练所得；当前数据量不足以训练模型，详见可解释风险预测报告。");
        if (coverage < RiskModelConfig.LOW_COVERAGE_THRESHOLD) {
            List<String> missing = new ArrayList<>();
            for (String feature : RiskModelConfig.weights().keySet()) {
                if (features.get(feature) == null) {
                    missing.add(RiskModelConfig.label(feature));
                }
            }
            sb.append(" 已观测特征仅覆盖 ")
                    .append(BigDecimal.valueOf(coverage).multiply(BigDecimal.valueOf(100))
                            .setScale(0, RoundingMode.HALF_UP).toPlainString())
                    .append("% 的权重，结论仅供参考；缺失：")
                    .append(String.join("、", missing)).append("。");
        }
        return sb.toString();
    }
}
