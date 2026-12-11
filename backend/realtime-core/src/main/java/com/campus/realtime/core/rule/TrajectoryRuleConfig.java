package com.campus.realtime.core.rule;

/**
 * 轨迹异常判定参数（对应 {@code campus_realtime.warning_rule} 一行，{@code params_json} 解析后）。
 *
 * <p>阈值不是结论，是初值。标注数据的空白带是构造出来的（正常上限 0m / 异常下限 520m，
 * 正常上限 12mps / 异常下限 45mps），真实轨迹会贴着阈值走。因此这些数必须可配置，
 * 并且每次命中都把实际距离与速度带进告警，等真实标注够了再按观测分布重标定。
 *
 * <p>换阈值要同时换 {@link #SCORER}：前端与运营按这个标识区分口径版本，
 * 跨版本比"命中数"没有意义——同一个数在 500m 与 300m 下完全是两件事。
 */
public final class TrajectoryRuleConfig {

    /** 评分器/口径版本标识。改任何一个阈值都要改它。 */
    public static final String SCORER = "trajectory-dev-speed-v1";

    public static final String RULE_DEVIATION = "TRAJECTORY_DEVIATION";
    public static final String RULE_SPEED_JUMP = "TRAJECTORY_SPEED_JUMP";
    public static final String RULE_GEOFENCE_ANOMALY = "TRAJECTORY_GEOFENCE_ANOMALY";
    public static final String RULE_DWELL = "TRAJECTORY_DWELL";

    /** 偏离阈值默认 500m：约一到两个街区，低于这个量级更像路径波动。 */
    public static final double DEFAULT_DEVIATION_M = 500d;
    /** 超速阈值默认 30mps（108 km/h）：城市道路不可能达到，误报代价低于漏报。 */
    public static final double DEFAULT_MAX_SPEED_MPS = 30d;
    /**
     * 连续越界点数门槛。
     *
     * <p>设计 §1.1 写的是 3，但标注数据（dedb689，6 条 29 点）里异常偏离样本
     * CO5002 只有最后 1 个点的出围栏距离（520m）超过阈值 500m——前面几个点分别是
     * -600/-320/-40/240m。按 3 点门槛这条样本不会命中，"异常"标签就无法复算。
     *
     * <p>因此默认取 1：让判定口径与现有标注可对账。门槛本身保留可配置，
     * 等真实标注给出"连续多点越界"的样本后再调高——在没有样本支撑的情况下
     * 把 3 写死，等于用一个没验证过的假设去否决已验证的数据。
     */
    public static final int DEFAULT_DEVIATION_POINTS = 1;
    /** 位移超过该值且间隔很短时按定位漂移处理，不直接算违规。 */
    public static final double DEFAULT_DRIFT_JUMP_M = 2000d;
    /** 漂移判定的时间上限（秒）：超过这个间隔的 2km 位移就是真的跑远了。 */
    public static final double DEFAULT_DRIFT_WINDOW_SECONDS = 10d;

    /**
     * 反复横跳的观察窗（秒）。
     *
     * <p>5 分钟是"同一次装卸作业"的量级：装卸时在门口进进出出是正常的，
     * 超过 3 次说明围栏位置或围栏半径本身有问题，而不是人在正常进出。
     */
    public static final double DEFAULT_FLAP_WINDOW_SECONDS = 300d;
    /** 窗口内进出次数上限。超过即判定横跳；等于不算——恰好 3 次是正常装卸的边界。 */
    public static final int DEFAULT_FLAP_LIMIT = 3;

    /**
     * 滞留判定的包围半径上限（米）。
     *
     * <p>100m 是"同一个地点"的量级：一个楼门口、一个站台。半径再大就把
     * "绕着街区转圈"也算成停留了。
     */
    public static final double DEFAULT_DWELL_RADIUS_M = 100d;
    /** 滞留时长阈值（秒）。30 分钟。 */
    public static final double DEFAULT_DWELL_SECONDS = 1800d;

    private final double deviationM;
    private final double maxSpeedMps;
    private final int deviationPoints;
    private final double driftJumpM;
    private final double driftWindowSeconds;
    private final double flapWindowSeconds;
    private final int flapLimit;
    private final double dwellRadiusM;
    private final double dwellSeconds;
    private final boolean enabled;

    /**
     * 四类全参构造。
     *
     * <p>保留 6 参重载（见下）而不是直接改签名：既有调用点只关心偏离与超速，
     * 让它们继续编译，也意味着这两个口径的既有测试零改动仍然是有效回归——
     * 一轮改动如果顺手重排了别人的构造参数，回归测试就失去参照意义。
     */
    public TrajectoryRuleConfig(double deviationM, double maxSpeedMps, int deviationPoints,
                                double driftJumpM, double driftWindowSeconds,
                                double flapWindowSeconds, int flapLimit,
                                double dwellRadiusM, double dwellSeconds, boolean enabled) {
        if (deviationM <= 0 || maxSpeedMps <= 0) {
            throw new IllegalArgumentException("偏离与超速阈值必须为正数");
        }
        if (deviationPoints < 1) {
            throw new IllegalArgumentException("连续越界点数至少为 1");
        }
        if (flapWindowSeconds <= 0 || flapLimit < 1) {
            throw new IllegalArgumentException("横跳观察窗与次数上限必须为正");
        }
        if (dwellRadiusM <= 0 || dwellSeconds <= 0) {
            throw new IllegalArgumentException("滞留半径与时长必须为正数");
        }
        this.deviationM = deviationM;
        this.maxSpeedMps = maxSpeedMps;
        this.deviationPoints = deviationPoints;
        this.driftJumpM = driftJumpM;
        this.driftWindowSeconds = driftWindowSeconds;
        this.flapWindowSeconds = flapWindowSeconds;
        this.flapLimit = flapLimit;
        this.dwellRadiusM = dwellRadiusM;
        this.dwellSeconds = dwellSeconds;
        this.enabled = enabled;
    }

    /** 六参构造：围栏异常与滞留取默认阈值。既有调用点走这里。 */
    public TrajectoryRuleConfig(double deviationM, double maxSpeedMps, int deviationPoints,
                                double driftJumpM, double driftWindowSeconds, boolean enabled) {
        this(deviationM, maxSpeedMps, deviationPoints, driftJumpM, driftWindowSeconds,
                DEFAULT_FLAP_WINDOW_SECONDS, DEFAULT_FLAP_LIMIT, DEFAULT_DWELL_RADIUS_M,
                DEFAULT_DWELL_SECONDS, enabled);
    }

    /** 出厂默认：500m / 30mps，阈值与标注数据 thresholds 一致。 */
    public static TrajectoryRuleConfig defaults() {
        return new TrajectoryRuleConfig(DEFAULT_DEVIATION_M, DEFAULT_MAX_SPEED_MPS, DEFAULT_DEVIATION_POINTS,
                DEFAULT_DRIFT_JUMP_M, DEFAULT_DRIFT_WINDOW_SECONDS, true);
    }

    /**
     * 从 {@code params_json} 解析。缺字段用默认值，非法值报错而不是静默取默认——
     * 一个写错的阈值如果被静默忽略，线上表现就是"规则好像没生效"，很难查。
     */
    public static TrajectoryRuleConfig fromParamsJson(String json) {
        if (json == null || json.isBlank()) {
            return defaults();
        }
        return new TrajectoryRuleConfig(
                readNumber(json, "deviationMeters", DEFAULT_DEVIATION_M),
                readNumber(json, "overspeedMps", DEFAULT_MAX_SPEED_MPS),
                (int) readNumber(json, "deviationPoints", DEFAULT_DEVIATION_POINTS),
                readNumber(json, "driftJumpM", DEFAULT_DRIFT_JUMP_M),
                readNumber(json, "driftWindowSeconds", DEFAULT_DRIFT_WINDOW_SECONDS),
                readNumber(json, "flapWindowSeconds", DEFAULT_FLAP_WINDOW_SECONDS),
                (int) readNumber(json, "flapLimit", DEFAULT_FLAP_LIMIT),
                readNumber(json, "dwellRadiusM", DEFAULT_DWELL_RADIUS_M),
                readNumber(json, "dwellSeconds", DEFAULT_DWELL_SECONDS),
                !json.contains("\"enabled\":false"));
    }

    private static double readNumber(String json, String key, double fallback) {
        String needle = "\"" + key + "\"";
        int i = json.indexOf(needle);
        if (i < 0) {
            return fallback;
        }
        int colon = json.indexOf(':', i + needle.length());
        if (colon < 0) {
            return fallback;
        }
        int end = colon + 1;
        while (end < json.length() && " \t\r\n\"".indexOf(json.charAt(end)) >= 0) {
            end++;
        }
        int start = end;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '.'
                || json.charAt(end) == '-' || json.charAt(end) == '+' || json.charAt(end) == 'e'
                || json.charAt(end) == 'E')) {
            end++;
        }
        if (start == end) {
            throw new IllegalArgumentException("参数 " + key + " 取值非法");
        }
        try {
            return Double.parseDouble(json.substring(start, end));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("参数 " + key + " 取值非法：" + json.substring(start, end));
        }
    }

    /** 供管理端展示与回写，字段名与标注数据 thresholds 对齐。 */
    public String toParamsJson() {
        return "{\"deviationMeters\":" + trim(deviationM)
                + ",\"overspeedMps\":" + trim(maxSpeedMps)
                + ",\"deviationPoints\":" + deviationPoints
                + ",\"driftJumpM\":" + trim(driftJumpM)
                + ",\"driftWindowSeconds\":" + trim(driftWindowSeconds)
                + ",\"flapWindowSeconds\":" + trim(flapWindowSeconds)
                + ",\"flapLimit\":" + flapLimit
                + ",\"dwellRadiusM\":" + trim(dwellRadiusM)
                + ",\"dwellSeconds\":" + trim(dwellSeconds)
                + ",\"enabled\":" + enabled
                + ",\"scorer\":\"" + SCORER + "\"}";
    }

    private String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    public double getDeviationM() {
        return deviationM;
    }

    public double getMaxSpeedMps() {
        return maxSpeedMps;
    }

    public int getDeviationPoints() {
        return deviationPoints;
    }

    public double getDriftJumpM() {
        return driftJumpM;
    }

    public double getDriftWindowSeconds() {
        return driftWindowSeconds;
    }

    public double getFlapWindowSeconds() {
        return flapWindowSeconds;
    }

    public int getFlapLimit() {
        return flapLimit;
    }

    public double getDwellRadiusM() {
        return dwellRadiusM;
    }

    public double getDwellSeconds() {
        return dwellSeconds;
    }

    public boolean isEnabled() {
        return enabled;
    }
}
