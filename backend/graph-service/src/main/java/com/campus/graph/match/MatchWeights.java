package com.campus.graph.match;

/**
 * 供需双边匹配的权重常量——集中一处，便于调参与断言。
 *
 * <p>为什么不在配置里：权重是经验值（无标注数据可验证），但换权重必须同时换 {@link #SCORER}
 * 标识，前端据此判断口径版本；把它放进场景配置会让"配置改一行、分数全变、前端却以为同一版"。
 * 等有标注数据后再考虑配置化。
 *
 * <p>权重口径见 docs/第三轮asOf与双边匹配设计.md §2.3/§2.4，两侧各自合计为 1。
 */
public final class MatchWeights {

    /** 评分器标识。换权重必须换这个值，跨版本不比总分。 */
    public static final String SCORER = "equal-weight";

    // ---- 需求侧（任务挑人）：技能是硬门槛，权重最高 ----
    public static final double DEMAND_SKILL_COVERAGE = 0.40;
    public static final double DEMAND_SKILL_LEVEL = 0.20;
    public static final double DEMAND_DISTANCE = 0.25;
    public static final double DEMAND_RELIABILITY = 0.15;

    // ---- 供给侧（人挑任务）：先看够不够得着，再看划不划算 ----
    public static final double SUPPLY_AREA = 0.35;
    public static final double SUPPLY_INCOME = 0.30;
    public static final double SUPPLY_URGENCY = 0.15;
    public static final double SUPPLY_LOAD = 0.20;

    /** 距离因子归零点：超过这个距离按 0 计，再远接了也不划算 */
    public static final double MAX_DISTANCE_KM = 10.0;
    /** 收入封顶：50 元以上的单不再绝对碾压 */
    public static final double INCOME_CAP = 50.0;
    /** 负载封顶：手上满 3 单的推了也不接 */
    public static final int MAX_ACTIVE_ORDERS = 3;
    /** 技能等级满分 */
    public static final double SKILL_LEVEL_MAX = 5.0;
    /** 紧急度满分 */
    public static final double URGENCY_MAX = 3.0;
    /** 可靠度由配置表达式算出，量纲不在 0-1，用前除以该值裁剪 */
    public static final double RELIABILITY_SCALE = 100.0;

    /**
     * 缺数据时的中性值。
     *
     * <p>不记 0：缺坐标不等于不可达、缺预算不等于白干。记 0 会让"数据没录"和"条件极差"
     * 在排序里表现一致，运营也就没法从低分里区分该补数据还是该改规则。
     */
    public static final double NEUTRAL = 0.5;

    public static final int DEFAULT_TOP = 10;
    public static final int MAX_TOP = 50;

    private MatchWeights() {
    }
}
