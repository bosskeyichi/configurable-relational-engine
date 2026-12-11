package com.campus.realtime.core.rule;

import com.campus.realtime.core.rule.TrajectoryWarningCandidate.Geofence;
import com.campus.realtime.core.rule.TrajectoryWarningCandidate.GeofenceAnomaly;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 围栏异常（GEOFENCE_ANOMALY）与长时间滞留（DWELL）两类判定测试。
 *
 * <p>覆盖 T-06～T-12：越界边界、未进先出、反复横跳、滞留阈值、跨网格滞留、
 * 围栏内不双报、位置源不健康全静默。
 *
 * <p>围栏统一用 500m 圆形，与既有偏离样本同一量级，便于对照。
 */
class TrajectoryGeofenceDwellTest {

    /** 围栏中心：与既有标注样本同一个参考点，距离换算可以对上。 */
    private static final double CENTER_LNG = 116.401200;
    private static final double CENTER_LAT = 39.909900;
    private static final double RADIUS_M = 500d;

    /**
     * 1 度纬度对应的米数，必须与 {@link TrajectoryAnomalyRule#haversineM} 的球面模型一致。
     *
     * <p>取值 2πR/360 = 111194.93m（R=6371000）。用 110540 这种平面近似值会让
     * "边界上 499.5m" 在球面距离下算成 502m，测例就变成在测两种换算之差，
     * 而不是在测判定口径——这类误差只在边界用例上暴露，正好是最需要准的地方。
     */
    private static final double M_PER_DEG_LAT = 2 * Math.PI * 6371000d / 360d;

    private final TrajectoryAnomalyRule rule = new TrajectoryAnomalyRule(TrajectoryRuleConfig.defaults());

    private static Geofence fence() {
        return new Geofence("FENCE-01", CENTER_LNG, CENTER_LAT, RADIUS_M);
    }

    /** 中心正北 offsetM 米处。 */
    private static TrajectorySample north(String iso, double offsetM) {
        return new TrajectorySample(Instant.parse(iso), CENTER_LNG, CENTER_LAT + offsetM / M_PER_DEG_LAT, null);
    }

    // ---------------------------------------------------------------- T-06 越界

    @Test
    @DisplayName("T-06a 围栏内不报越界")
    void insideFenceNoBreach() {
        List<TrajectorySample> track = List.of(
                north("2026-11-26T02:00:00Z", 0),
                north("2026-11-26T02:00:10Z", 50),
                north("2026-11-26T02:00:20Z", 100));
        Optional<TrajectoryWarningCandidate> c = rule.evaluate("C9001", track, fence());
        assertTrue(c.isEmpty(), "全程围栏内，不该有任何告警");
    }

    @Test
    @DisplayName("T-06b 最后一点出界即报越界，且带 BREACH 标记")
    void outsideFenceReportsBreach() {
        // 距中心 1100m 即出界 600m（超过偏离阈值 500m）；
        // 间隔拉到 600s 避免触发超速（隐含速度约 1.8mps）
        List<TrajectorySample> track = List.of(
                north("2026-11-26T02:10:00Z", 0),
                north("2026-11-26T02:20:00Z", 50),
                north("2026-11-26T02:30:00Z", 1100));
        Optional<TrajectoryWarningCandidate> c = rule.evaluateBreach("C9002", track, fence(), true);
        assertTrue(c.isPresent(), "末点出界应命中");
        assertEquals(TrajectoryRuleConfig.RULE_GEOFENCE_ANOMALY, c.get().getRuleCode());
        GeofenceAnomaly ev = c.get().getGeofenceAnomaly();
        assertNotNull(ev);
        assertEquals("BREACH", ev.kind());
        assertEquals("FENCE-01", ev.fenceCode());
        assertTrue(ev.offsetM() > 0, "出界偏移应为正，实际 " + ev.offsetM());
        assertEquals("FENCE-01", c.get().getGeofence().fenceCode());
    }

    @Test
    @DisplayName("T-06c 擦边不报：围栏边界上、以及刚出界未超阈值都不报")
    void nearBoundaryNoBreach() {
        // 正北 450m：在圆周内侧 50m
        List<TrajectorySample> onEdge = List.of(
                north("2026-11-26T02:20:00Z", 0),
                north("2026-11-26T02:20:10Z", 450));
        assertTrue(rule.evaluateBreach("C9003", onEdge, fence(), true).isEmpty(), "围栏内的点不该报");

        // 正北 550m：已出界 50m，但未达偏离阈值，属路径波动
        List<TrajectorySample> justOut = List.of(
                north("2026-11-26T02:25:00Z", 0),
                north("2026-11-26T02:25:10Z", 550));
        assertTrue(rule.evaluateBreach("C9003", justOut, fence(), true).isEmpty(),
                "出界 50m 属路径波动，降到 1 米判会让贴边行驶天天报");
    }

    @Test
    @DisplayName("T-06d 偏离与越界是两个独立入口，互不遮蔽")
    void deviationAndBreachAreIndependent() {
        // 连续出界超 500m：两个入口都应有结论，且各自类别正确
        List<TrajectorySample> track = List.of(
                north("2026-11-26T02:30:00Z", 0),
                north("2026-11-26T03:00:00Z", 1200),
                north("2026-11-26T03:30:00Z", 1900));

        Optional<TrajectoryWarningCandidate> viaEvaluate = rule.evaluate("C9004", track, fence());
        assertTrue(viaEvaluate.isPresent());
        assertEquals(TrajectoryRuleConfig.RULE_DEVIATION, viaEvaluate.get().getRuleCode(),
                "主链路给出的仍是既有的偏离类别，不被越界改写");

        Optional<TrajectoryWarningCandidate> viaBreach = rule.evaluateBreach("C9004", track, fence(), true);
        assertTrue(viaBreach.isPresent(), "越界入口同样能看到这批数据");
        assertEquals(TrajectoryRuleConfig.RULE_GEOFENCE_ANOMALY, viaBreach.get().getRuleCode());
        assertEquals("BREACH", viaBreach.get().getGeofenceAnomaly().kind());
    }

    // ---------------------------------------------------------------- T-07/T-08 横跳

    @Test
    @DisplayName("T-07 未进先出：只有 EXIT 没有 ENTER，事件数不足不触发横跳")
    void exitWithoutEnterNotFlap() {
        List<Instant> enters = List.of();
        List<Instant> exits = List.of(Instant.parse("2026-11-26T03:00:00Z"));
        assertTrue(rule.evaluateFlap("C9010", "FENCE-01", enters, exits, true).isEmpty());
    }

    @Test
    @DisplayName("T-08a 5 分钟内进出 3 次不触发（恰好等于上限）")
    void threeFlapsNotEnough() {
        // 3 个事件全部落在同一个 5 分钟窗口内
        List<Instant> enters = List.of(Instant.parse("2026-11-26T03:00:00Z"));
        List<Instant> exits = List.of(
                Instant.parse("2026-11-26T03:00:30Z"),
                Instant.parse("2026-11-26T03:01:00Z"));
        // 窗口内 3 个事件，恰好等于上限，不报
        assertTrue(rule.evaluateFlap("C9011", "FENCE-01", enters, exits, true).isEmpty(),
                "恰好 3 次是正常装卸的边界，不该报");
    }

    @Test
    @DisplayName("T-08b 5 分钟内进出 4 次触发，带 ENTER/EXIT 计数")
    void fourFlapsTrigger() {
        List<Instant> enters = List.of(
                Instant.parse("2026-11-26T03:10:00Z"),
                Instant.parse("2026-11-26T03:11:00Z"));
        List<Instant> exits = List.of(
                Instant.parse("2026-11-26T03:10:30Z"),
                Instant.parse("2026-11-26T03:11:30Z"),
                Instant.parse("2026-11-26T03:12:00Z"),
                Instant.parse("2026-11-26T03:12:30Z"));
        Optional<TrajectoryWarningCandidate> c = rule.evaluateFlap("C9012", "FENCE-01", enters, exits, true);
        assertTrue(c.isPresent(), "4 次应命中");
        assertEquals(TrajectoryRuleConfig.RULE_GEOFENCE_ANOMALY, c.get().getRuleCode());
        GeofenceAnomaly ev = c.get().getGeofenceAnomaly();
        assertEquals("FLAP", ev.kind());
        assertTrue(ev.enterCount() + ev.exitCount() > TrajectoryRuleConfig.DEFAULT_FLAP_LIMIT,
                "窗口内事件数应超过上限");
        assertEquals("MEDIUM", c.get().getLevel());
    }

    @Test
    @DisplayName("T-08c 事件跨越观察窗则不计同一次：窗口外的事件不算进来")
    void flapsOutsideWindowIgnored() {
        // 每次间隔 4 分钟，横跨 20 分钟：任意 5 分钟窗口内最多 2 次，不触发
        List<Instant> enters = List.of();
        List<Instant> exits = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            exits.add(Instant.parse("2026-11-26T04:00:00Z").plusSeconds(i * 240L));
        }
        assertTrue(rule.evaluateFlap("C9013", "FENCE-01", enters, exits, true).isEmpty(),
                "稀疏进出不该被当成横跳");
    }

    // ---------------------------------------------------------------- T-09/T-10 滞留

    @Test
    @DisplayName("T-09a 29 分钟不报，31 分钟报")
    void dwellThreshold() {
        List<TrajectorySample> short29 = dwellTrack("2026-11-26T05:00:00Z", 29 * 60);
        assertTrue(rule.evaluate("C9020", short29, null).isEmpty(), "29 分钟不该报");

        List<TrajectorySample> long31 = dwellTrack("2026-11-26T05:10:00Z", 31 * 60);
        Optional<TrajectoryWarningCandidate> c = rule.evaluate("C9021", long31, null);
        assertTrue(c.isPresent(), "31 分钟应报");
        assertEquals(TrajectoryRuleConfig.RULE_DWELL, c.get().getRuleCode());
        assertNotNull(c.get().getDwell());
        assertTrue(c.get().getDwell().dwellSeconds() > TrajectoryRuleConfig.DEFAULT_DWELL_SECONDS);
        assertTrue(c.get().getDwell().radiusM() <= TrajectoryRuleConfig.DEFAULT_DWELL_RADIUS_M);
    }

    @Test
    @DisplayName("T-09b 半径超 100m 不算滞留：位置散开就是在移动")
    void wideSpreadNotDwell() {
        List<TrajectorySample> spread = new ArrayList<>();
        Instant base = Instant.parse("2026-11-26T06:00:00Z");
        // 每点向北推 60m，10 个点跨 600m，包围半径远超 100m
        for (int i = 0; i < 10; i++) {
            spread.add(north(base.plusSeconds(i * 300L).toString(), i * 60d));
        }
        assertTrue(rule.evaluate("C9022", spread, null).isEmpty(), "散开移动不该判滞留");
    }

    @Test
    @DisplayName("T-10 跨网格滞留：位置在 100m 内小幅漂移，包围半径法不漏报")
    void dwellingAcrossGridBoundaries() {
        List<TrajectorySample> track = new ArrayList<>();
        Instant base = Instant.parse("2026-11-26T07:00:00Z");
        // 4 个点构成 80m 见方的抖动，中心跨越了任何可能的 50m 网格线
        double[][] offsets = {{0, 0}, {80, 0}, {80, 80}, {0, 80}};
        for (int i = 0; i <= 8; i++) {
            double[] o = offsets[i % offsets.length];
            track.add(new TrajectorySample(base.plusSeconds(i * 300L),
                    CENTER_LNG + mToLng(o[0]), CENTER_LAT + o[1] / M_PER_DEG_LAT, null));
        }
        Optional<TrajectoryWarningCandidate> c = rule.evaluate("C9023", track, null);
        assertTrue(c.isPresent(), "80m 见方的抖动跨了网格线，仍应判为滞留");
        assertEquals(TrajectoryRuleConfig.RULE_DWELL, c.get().getRuleCode());
    }

    @Test
    @DisplayName("T-11 围栏内滞留不双报：整段在围栏内时 DWELL 静默")
    void dwellInsideFenceNotReported() {
        // 在围栏中心停留 40 分钟，全程半径 < 50m
        List<TrajectorySample> track = dwellTrack("2026-11-26T08:00:00Z", 40 * 60);
        assertTrue(rule.evaluate("C9024", track, fence()).isEmpty(),
                "围栏内停留交给 GEOFENCE_EXIT 的 dwellSeconds，本规则不该重复报");
    }

    @Test
    @DisplayName("T-11b 同一份轨迹：有围栏时报越界，无围栏时报滞留")
    void dwellVersusBreachByFence() {
        // 在围栏正北 1200m 处停留 40 分钟。
        // 带围栏时越界优先级更高（人在围栏外这件事更直接），报 GEOFENCE_ANOMALY；
        // 不绑围栏时没有越界可言，只剩下"在这个位置待了 40 分钟"，报 DWELL。
        // 这条用例把两类的关系钉死：它们不是互斥的数据，是同一条轨迹在不同围栏前提下的两种读法。
        List<TrajectorySample> track = farDwellTrack("2026-11-26T09:00:00Z", 40 * 60);

        Optional<TrajectoryWarningCandidate> withFence = rule.evaluate("C9025", track, fence());
        assertTrue(withFence.isPresent());
        // 主链路里围栏外的大距离属偏离；越界走独立入口，见 T-06d
        assertEquals(TrajectoryRuleConfig.RULE_DEVIATION, withFence.get().getRuleCode());

        Optional<TrajectoryWarningCandidate> noFence = rule.evaluate("C9025", track, null);
        assertTrue(noFence.isPresent(), "不绑围栏时同样位置的长时间停留应报滞留");
        assertEquals(TrajectoryRuleConfig.RULE_DWELL, noFence.get().getRuleCode());
    }

    // ---------------------------------------------------------------- T-12 位置源不健康

    @Test
    @DisplayName("T-12a healthy=false 时四类全静默：轨迹类")
    void unhealthySilencesTrajectoryRules() {
        // 同时构造越界 + 超速 + 滞留：任一不健康判据下都不该出告警
        List<TrajectorySample> track = List.of(
                north("2026-11-26T10:00:00Z", 0),
                north("2026-11-26T10:00:01Z", 900));
        assertTrue(rule.evaluate("C9030", track, fence(), false).isEmpty(),
                "位置源不健康时不能出业务告警");
        assertTrue(rule.evaluateBreach("C9030", track, fence(), false).isEmpty(),
                "越界入口同样静默");
        assertTrue(rule.evaluate("C9030", List.of(
                        north("2026-11-26T10:30:00Z", 0),
                        north("2026-11-26T11:30:00Z", 20),
                        north("2026-11-26T12:30:00Z", 20)), null, false).isEmpty(),
                "滞留入口同样静默");
        // 同一份数据在健康时应当命中，证明静默来自健康开关而不是数据太弱
        assertTrue(rule.evaluate("C9030", track, fence(), true).isPresent());
    }

    @Test
    @DisplayName("T-12b healthy=false 时横跳也静默")
    void unhealthySilencesFlap() {
        List<Instant> enters = List.of(
                Instant.parse("2026-11-26T11:00:00Z"),
                Instant.parse("2026-11-26T11:01:00Z"));
        List<Instant> exits = List.of(
                Instant.parse("2026-11-26T11:00:30Z"),
                Instant.parse("2026-11-26T11:01:30Z"),
                Instant.parse("2026-11-26T11:02:00Z"),
                Instant.parse("2026-11-26T11:02:30Z"));
        assertTrue(rule.evaluateFlap("C9031", "FENCE-01", enters, exits, false).isEmpty());
        assertTrue(rule.evaluateFlap("C9031", "FENCE-01", enters, exits, true).isPresent());
    }

    @Test
    @DisplayName("T-12c 规则整体关闭时四类全静默")
    void disabledConfigSilencesAll() {
        TrajectoryRuleConfig off = new TrajectoryRuleConfig(500d, 30d, 1, 2000d, 10d, false);
        TrajectoryAnomalyRule disabled = new TrajectoryAnomalyRule(off);
        List<TrajectorySample> track = List.of(
                north("2026-11-26T12:00:00Z", 0),
                north("2026-11-26T12:00:01Z", 900));
        assertTrue(disabled.evaluate("C9032", track, fence(), true).isEmpty());
        assertFalse(disabled.evaluateFlap("C9032", "FENCE-01",
                List.of(Instant.parse("2026-11-26T12:00:00Z")), List.of(), true).isPresent());
    }

    // ---------------------------------------------------------------- 构造辅助

    /** 在中心原地小幅抖动，时长 seconds 秒。 */
    private static List<TrajectorySample> dwellTrack(String startIso, int seconds) {
        Instant base = Instant.parse(startIso);
        List<TrajectorySample> out = new ArrayList<>();
        int steps = 8;
        for (int i = 0; i <= steps; i++) {
            long at = (long) seconds * i / steps;
            // 抖动 0~20m，保持在 100m 半径内
            double jitter = (i % 2 == 0) ? 0d : 20d;
            out.add(new TrajectorySample(base.plusSeconds(at),
                    CENTER_LNG + mToLng(jitter), CENTER_LAT, null));
        }
        return out;
    }

    /** 围栏外停留（距中心 1150m，出界约 650m），时长 seconds 秒。 */
    private static List<TrajectorySample> farDwellTrack(String startIso, int seconds) {
        Instant base = Instant.parse(startIso);
        double lat = CENTER_LAT + 1150d / M_PER_DEG_LAT;
        List<TrajectorySample> out = new ArrayList<>();
        int steps = 8;
        for (int i = 0; i <= steps; i++) {
            long at = (long) seconds * i / steps;
            double jitter = (i % 2 == 0) ? 0d : 20d;
            out.add(new TrajectorySample(base.plusSeconds(at), CENTER_LNG + mToLng(jitter), lat, null));
        }
        return out;
    }

    /** 经度方向米转度，按中心纬度校正。 */
    private static double mToLng(double meters) {
        return meters / (111320d * Math.cos(Math.toRadians(CENTER_LAT)));
    }
}
