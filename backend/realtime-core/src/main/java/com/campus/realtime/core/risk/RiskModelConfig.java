package com.campus.realtime.core.risk;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 可解释风险评分的权重与基准。
 *
 * <p>为什么权重写死在代码里而不是配置表：这些权重是人工设定的先验，不是从数据学出来的，
 * 改动它们等于改动判定口径，必须走评审与版本号变更；放进可热改的配置会让"同一份画像今天
 * 62 分明天 71 分"变得无法解释。{@link #MODEL_VERSION} 随权重变更递增，历史分数据此回溯。
 *
 * <p>为什么是规则而不是模型：训练需要「特征 + 是否真的出过事」的标注样本，本系统当前
 * 画像宽表只有个位数行、{@code warning_event} 为 0 行，任何训练出来的 AUC 都不可信。
 * 详见 docs/第十六轮可解释风险预测报告.md 的样本量实测一节。
 */
public final class RiskModelConfig {

    /** 评分口径版本；权重或基准任一变更都要递增。 */
    public static final String MODEL_VERSION = "rule-v1";

    /** 特征权重（和为 1.0）。 */
    private static final Map<String, BigDecimal> WEIGHTS = new LinkedHashMap<>();

    /** 健康侧基准：取值在该基准以内视为无风险贡献。 */
    private static final Map<String, BigDecimal> BASELINES = new LinkedHashMap<>();

    /** 特征中文名。 */
    private static final Map<String, String> LABELS = new LinkedHashMap<>();

    /** 每个特征的偏离满量程：偏离达到这个幅度即算"最坏"，偏离度封顶 1。 */
    private static final Map<String, BigDecimal> FULL_SCALE = new LinkedHashMap<>();

    /** 取值越高越危险的特征；其余按"越低越危险"处理。 */
    private static final java.util.Set<String> HIGHER_IS_WORSE = java.util.Set.of(
            RiskFeatureSet.FAIL_COURSE_COUNT);

    static {
        // 权重依据：消费与学业是已知的失联/困难信号里最直接的两项，合计 0.65；
        // 入馆与登录是行为活跃度代理，容易受设备更换、门禁改造影响，权重压低到 0.35。
        WEIGHTS.put(RiskFeatureSet.CONSUME_AVG30D, new BigDecimal("0.35"));
        WEIGHTS.put(RiskFeatureSet.FAIL_COURSE_COUNT, new BigDecimal("0.30"));
        WEIGHTS.put(RiskFeatureSet.GPA, new BigDecimal("0.15"));
        WEIGHTS.put(RiskFeatureSet.LIB_GATE_COUNT30D, new BigDecimal("0.12"));
        WEIGHTS.put(RiskFeatureSet.LOGIN_COUNT30D, new BigDecimal("0.08"));

        // 基准取「明显异常」的门槛而不是全校均值：用均值会让一半人天然带分，
        // 风险分变成"相对排名"而不是"是否异常"。消费 10 元/日与预警规则 Q-E 的 10.00 元口径一致。
        BASELINES.put(RiskFeatureSet.CONSUME_AVG30D, new BigDecimal("10.00"));
        BASELINES.put(RiskFeatureSet.FAIL_COURSE_COUNT, new BigDecimal("0"));
        BASELINES.put(RiskFeatureSet.GPA, new BigDecimal("2.00"));
        BASELINES.put(RiskFeatureSet.LIB_GATE_COUNT30D, new BigDecimal("3"));
        BASELINES.put(RiskFeatureSet.LOGIN_COUNT30D, new BigDecimal("3"));

        LABELS.put(RiskFeatureSet.CONSUME_AVG30D, "近30天日均消费");
        LABELS.put(RiskFeatureSet.FAIL_COURSE_COUNT, "挂科门数");
        LABELS.put(RiskFeatureSet.GPA, "绩点");
        LABELS.put(RiskFeatureSet.LIB_GATE_COUNT30D, "近30天入馆次数");
        LABELS.put(RiskFeatureSet.LOGIN_COUNT30D, "近30天登录次数");

        // 满量程：消费 10 元降到 0 元即到顶；挂科 3 门封顶；绩点 2.0 跌到 0 封顶；
        // 入馆/登录从 3 次降到 0 次即到顶。取值来自业务判断，不是拟合结果。
        FULL_SCALE.put(RiskFeatureSet.CONSUME_AVG30D, new BigDecimal("10.00"));
        FULL_SCALE.put(RiskFeatureSet.FAIL_COURSE_COUNT, new BigDecimal("3"));
        FULL_SCALE.put(RiskFeatureSet.GPA, new BigDecimal("2.00"));
        FULL_SCALE.put(RiskFeatureSet.LIB_GATE_COUNT30D, new BigDecimal("3"));
        FULL_SCALE.put(RiskFeatureSet.LOGIN_COUNT30D, new BigDecimal("3"));
    }

    private RiskModelConfig() {
    }

    public static Map<String, BigDecimal> weights() {
        return java.util.Collections.unmodifiableMap(WEIGHTS);
    }

    public static BigDecimal weight(String feature) {
        return WEIGHTS.getOrDefault(feature, BigDecimal.ZERO);
    }

    public static BigDecimal baseline(String feature) {
        return BASELINES.get(feature);
    }

    public static String label(String feature) {
        return LABELS.getOrDefault(feature, feature);
    }

    public static BigDecimal fullScale(String feature) {
        return FULL_SCALE.get(feature);
    }

    public static boolean higherIsWorse(String feature) {
        return HIGHER_IS_WORSE.contains(feature);
    }

    /** 风险分到等级的切分点；改这里同样要递增 {@link #MODEL_VERSION}。 */
    public static String levelOf(double score) {
        if (score >= 70d) {
            return "HIGH";
        }
        if (score >= 40d) {
            return "MEDIUM";
        }
        return "LOW";
    }

    /** 覆盖率低于该值时，风险分照常给但要在 note 里点明证据不足。 */
    public static final double LOW_COVERAGE_THRESHOLD = 0.5d;
}
