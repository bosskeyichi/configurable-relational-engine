package com.campus.realtime.core.rule;

import com.campus.realtime.core.rule.TrajectoryWarningCandidate.Geofence;
import com.campus.realtime.core.rule.TrajectoryWarningCandidate.Point;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 轨迹异常判定测试，用标注数据集（config/engine/demo/trajectory-annotated.demo.json，
 * 6 条轨迹 29 个点）逐条对账，覆盖 T-01～T-05 与 W-01～W-04 的口径。
 *
 * <p>样本构造时做了互斥隔离：偏离样本最大速度 &lt; 30mps、超速样本出围栏距离 &lt; 500m。
 * 这条隔离是测试的基础——否则一条轨迹同时触发两类，就无法判断判定逻辑命中了哪一类。
 * 本测试最后单独断言这条隔离仍然成立，防止后续有人改数据把测例变成"两种都命中"。
 */
class TrajectoryAnomalyRuleTest {

    private static final double DEVIATION_M = 500d;
    private static final double OVERSPEED_MPS = 30d;

    private final TrajectoryAnomalyRule rule = new TrajectoryAnomalyRule(TrajectoryRuleConfig.defaults());

    private static Geofence fence(String code, double lng, double lat, double radiusM) {
        return new Geofence(code, lng, lat, radiusM);
    }

    private static TrajectorySample p(String atIso, double lng, double lat, double speed) {
        return new TrajectorySample(Instant.parse(atIso), lng, lat, speed);
    }

    private static Instant t(String iso) {
        return Instant.parse(iso);
    }

    // ---------------------------------------------------------------- 标注样本复现

    /** 标注数据 CO5001/deviation/normal：全程贴着围栏中心，最大速度 5mps。 */
    private List<TrajectorySample> normalDeviationTrack() {
        return List.of(
                p("2026-11-26T01:00:00Z", 116.401200, 39.909900, 5),
                p("2026-11-26T01:00:10Z", 116.401615, 39.910218, 5),
                p("2026-11-26T01:00:20Z", 116.402029, 39.910536, 5),
                p("2026-11-26T01:00:30Z", 116.402444, 39.910854, 5),
                p("2026-11-26T01:00:40Z", 116.402858, 39.911172, 5));
    }

    /** CO5002/deviation/abnormal：出围栏约 520m，速度压到 28mps 保证不触发超速。 */
    private List<TrajectorySample> abnormalDeviationTrack() {
        return List.of(
                p("2026-11-26T01:10:00Z", 116.401200, 39.909900, 28),
                p("2026-11-26T01:10:10Z", 116.402841, 39.912081, 28),
                p("2026-11-26T01:10:20Z", 116.404483, 39.914261, 28),
                p("2026-11-26T01:10:30Z", 116.406125, 39.916442, 28),
                p("2026-11-26T01:10:40Z", 116.407766, 39.918623, 28));
    }

    /** CO5003/overspeed/normal：12mps，围栏内。 */
    private List<TrajectorySample> normalSpeedTrack() {
        return List.of(
                p("2026-11-26T01:20:00Z", 116.387100, 39.916800, 12),
                p("2026-11-26T01:20:10Z", 116.388507, 39.916800, 12),
                p("2026-11-26T01:20:20Z", 116.389914, 39.916800, 12),
                p("2026-11-26T01:20:30Z", 116.391321, 39.916800, 12),
                p("2026-11-26T01:20:40Z", 116.392728, 39.916800, 12));
    }

    /** CO5001/overspeed/abnormal：45mps，出围栏约 150m（低于偏离阈值）。 */
    private List<TrajectorySample> abnormalSpeedTrack() {
        return List.of(
                p("2026-11-26T01:30:00Z", 116.387100, 39.916800, 45),
                p("2026-11-26T01:30:10Z", 116.387100, 39.912753, 45),
                p("2026-11-26T01:30:20Z", 116.387100, 39.908706, 45),
                p("2026-11-26T01:30:30Z", 116.387100, 39.904659, 45));
    }

    private static final Geofence CBD = fence("GF_CBD_A", 116.4012, 39.9099, 600);
    private static final Geofence SUBURB = fence("GF_SUBURB_B", 116.3871, 39.9168, 1200);

    // ---------------------------------------------------------------- T-01 ~ T-05

    @Test
    @DisplayName("T-01 偏离异常：连续越界点命中，证据带实际距离与阈值")
    void deviationTriggers() {
        Optional<TrajectoryWarningCandidate> hit = rule.evaluate("CR:1001", abnormalDeviationTrack(), CBD);
        assertTrue(hit.isPresent(), "标注为 abnormal 的偏离样本必须命中");
        TrajectoryWarningCandidate c = hit.get();
        assertEquals(TrajectoryRuleConfig.RULE_DEVIATION, c.getRuleCode());
        assertEquals("HIGH", c.getLevel());
        assertNotNull(c.getDeviation());
        assertTrue(c.getDeviation().maxDistanceM() > DEVIATION_M,
                "实际越界距离要大于阈值：" + c.getDeviation().maxDistanceM());
        assertEquals(DEVIATION_M, c.getDeviation().thresholdM(), 1e-9);
        // 命中时记录实际距离，供后续真实标注重标定
        assertTrue(c.getDeviation().maxDistanceM() > 480d,
                "标注样本出围栏约 520m，实测不应差太远：" + c.getDeviation().maxDistanceM());
        assertNotNull(c.getGeofence(), "偏离告警要带围栏快照");
        assertEquals("GF_CBD_A", c.getGeofence().fenceCode());
        assertEquals(TrajectoryRuleConfig.SCORER, c.getScorer());
    }

    @Test
    @DisplayName("T-02 偏离正常对照：围栏内行走不命中")
    void deviationNormalDoesNotTrigger() {
        assertTrue(rule.evaluate("CR:1001", normalDeviationTrack(), CBD).isEmpty(),
                "标注为 normal 的偏离样本不能命中");
    }

    @Test
    @DisplayName("T-03 超速异常：隐含速度超阈值命中，记录实际最大速度")
    void overspeedTriggers() {
        Optional<TrajectoryWarningCandidate> hit = rule.evaluate("CR:1001", abnormalSpeedTrack(), SUBURB);
        assertTrue(hit.isPresent(), "标注为 abnormal 的超速样本必须命中");
        TrajectoryWarningCandidate c = hit.get();
        assertEquals(TrajectoryRuleConfig.RULE_SPEED_JUMP, c.getRuleCode());
        assertNotNull(c.getSpeed());
        assertTrue(c.getSpeed().maxSpeedMps() > OVERSPEED_MPS,
                "记录的实际速度要大于阈值：" + c.getSpeed().maxSpeedMps());
        assertEquals(OVERSPEED_MPS, c.getSpeed().thresholdMps(), 1e-9);
        assertFalse(c.getSpeed().suspectedDrift(), "连续 45mps 是真的超速，不是坐标跳变");
        // 实测约 45mps：10 秒走约 450m
        assertEquals(45d, c.getSpeed().maxSpeedMps(), 1d);
    }

    @Test
    @DisplayName("T-04 超速正常对照：12mps 不命中")
    void overspeedNormalDoesNotTrigger() {
        assertTrue(rule.evaluate("CR:1003", normalSpeedTrack(), SUBURB).isEmpty());
    }

    @Test
    @DisplayName("T-05 两类互斥隔离：偏离样本不触发超速、超速样本不触发偏离")
    void labelsAreMutuallyIsolated() {
        // 偏离异常样本：命中偏离，且其蕴含速度不得超阈值
        TrajectoryWarningCandidate dev = rule.evaluate("CR:1002", abnormalDeviationTrack(), CBD).orElseThrow();
        assertEquals(TrajectoryRuleConfig.RULE_DEVIATION, dev.getRuleCode());
        assertTrue(maxImpliedSpeed(abnormalDeviationTrack()) <= OVERSPEED_MPS,
                "偏离样本的速度必须压在超速阈值下：" + maxImpliedSpeed(abnormalDeviationTrack()));

        // 超速异常样本：命中超速，且出围栏距离不超偏离阈值
        TrajectoryWarningCandidate spd = rule.evaluate("CR:1001", abnormalSpeedTrack(), SUBURB).orElseThrow();
        assertEquals(TrajectoryRuleConfig.RULE_SPEED_JUMP, spd.getRuleCode());
        double outOfFence = maxOutOfFence(abnormalSpeedTrack(), SUBURB);
        assertTrue(outOfFence <= DEVIATION_M, "超速样本的出围栏距离必须压在偏离阈值下：" + outOfFence);
    }

    // ---------------------------------------------------------------- 阈值边界

    @Test
    @DisplayName("边界：出围栏距离恰好等于阈值不命中（严格大于才算）")
    void deviationBoundaryIsStrict() {
        // 构造一点恰好落在"中心 + 半径 + 阈值"处
        // 边界用 0.5m 余量而不是卡在浮点相等上：球面距离经过三角运算，
        // "恰好 500m" 的坐标反算回来可能是 499.9999 或 500.0001，卡精确值会变成测浮点误差而不是测口径。
        TrajectorySample justInside = pointAtDistance(CBD, CBD.radiusM() + DEVIATION_M - 0.5d);
        assertTrue(rule.evaluate("CR:1", List.of(justInside, justInside, justInside), CBD).isEmpty(),
                "略低于阈值不命中");

        TrajectorySample justOutside = pointAtDistance(CBD, CBD.radiusM() + DEVIATION_M + 0.5d);
        assertTrue(rule.evaluate("CR:1", List.of(justOutside, justOutside, justOutside), CBD).isPresent(),
                "略高于阈值要命中");
    }

    @Test
    @DisplayName("边界：连续点数门槛可配置；调到 3 时单点越界不命中")
    void deviationNeedsConsecutivePoints() {
        // 默认门槛是 1（标注数据只支持单点越界，见 TrajectoryRuleConfig 的说明），
        // 门槛逻辑本身仍可用：这里显式把门槛调到 3 验证它真的在起作用
        TrajectoryAnomalyRule strict = new TrajectoryAnomalyRule(
                new TrajectoryRuleConfig(DEVIATION_M, OVERSPEED_MPS, 3, 2000, 10, true));
        TrajectorySample inside = pointAtDistance(CBD, 0);
        TrajectorySample outside = pointAtDistance(CBD, CBD.radiusM() + DEVIATION_M + 100d);
        List<TrajectorySample> oneOut = List.of(inside, outside, inside);
        assertTrue(strict.evaluate("CR:1", oneOut, CBD).isEmpty(),
                "门槛 3 时单点越界不报偏离");
        // 连续三点越界才命中
        List<TrajectorySample> threeOut = List.of(outside, outside, outside);
        assertTrue(strict.evaluate("CR:1", threeOut, CBD).isPresent(),
                "门槛 3 时连续三点越界要命中");
        // 默认门槛下同样的单点样本会命中，说明默认值与标注口径一致
        assertTrue(rule.evaluate("CR:1", oneOut, CBD).isPresent());
    }

    @Test
    @DisplayName("边界：中间回到围栏内则重新计数，不能连坐")
    void deviationResetsAfterReturn() {
        TrajectoryAnomalyRule strict = new TrajectoryAnomalyRule(
                new TrajectoryRuleConfig(DEVIATION_M, OVERSPEED_MPS, 3, 2000, 10, true));
        TrajectorySample inside = pointAtDistance(CBD, 0);
        TrajectorySample outside = pointAtDistance(CBD, CBD.radiusM() + DEVIATION_M + 100d);
        // 两段各只有 2 个连续越界点，任何一段都不到 3
        List<TrajectorySample> samples = List.of(
                outside, outside, inside, outside, outside, inside);
        assertTrue(strict.evaluate("CR:1", samples, CBD).isEmpty(),
                "回到围栏内要重新计数，否则两段短的会被拼成一段长的");
    }

    @Test
    @DisplayName("边界：速度恰好等于阈值不命中")
    void overspeedBoundaryIsStrict() {
        // 10 秒走 300m 恰好 30mps
        double metersPerDegLat = Math.toRadians(1) * 6371000d;
        double deltaLat = 300d / metersPerDegLat;
        List<TrajectorySample> samples = List.of(
                new TrajectorySample(t("2026-11-26T02:00:00Z"), 116.0, 39.0, null),
                new TrajectorySample(t("2026-11-26T02:00:10Z"), 116.0, 39.0 + deltaLat, null));
        assertTrue(rule.evaluate("CR:1", samples, null).isEmpty(),
                "恰好等于阈值不报超速，与标注脚本的 > 判定一致");
    }

    // ---------------------------------------------------------------- 定位漂移

    @Test
    @DisplayName("定位漂移：短间隔大位移标 suspectedDrift 并降为 LOW，不当违规")
    void shortIntervalLargeJumpIsDrift() {
        List<TrajectorySample> samples = List.of(
                new TrajectorySample(t("2026-11-26T03:00:00Z"), 116.0, 39.0, 5d),
                // 5 秒跳 3km ≈ 600mps：典型的 GPS 冷启动跳点
                new TrajectorySample(t("2026-11-26T03:00:05Z"), 116.035, 39.0, 5d));
        Optional<TrajectoryWarningCandidate> hit = rule.evaluate("CR:1", samples, null);
        assertTrue(hit.isPresent(), "漂移要留一条低优先级告警，便于排查数据质量");
        assertEquals("LOW", hit.get().getLevel());
        assertTrue(hit.get().getSpeed().suspectedDrift());
    }

    // ---------------------------------------------------------------- W-01 ~ W-04

    @Test
    @DisplayName("W-01 幂等：同一轨迹重复判定结果逐字段一致（dedupKey 相同）")
    void repeatedEvaluationIsIdempotent() {
        TrajectoryWarningCandidate first = rule.evaluate("CR:1002", abnormalDeviationTrack(), CBD).orElseThrow();
        TrajectoryWarningCandidate second = rule.evaluate("CR:1002", abnormalDeviationTrack(), CBD).orElseThrow();
        assertEquals(first.getDedupKey(), second.getDedupKey(), "小时桶去重键必须稳定");
        assertEquals(first.getOccurredAt(), second.getOccurredAt());
        assertEquals(first.getDeviation().maxDistanceM(), second.getDeviation().maxDistanceM(), 0d);
        assertEquals(first.getEvidencePoints().size(), second.getEvidencePoints().size());
    }

    @Test
    @DisplayName("W-02 去重键按小时桶：同一小时内多次命中得到同一个键")
    void dedupKeyIsHourly() {
        TrajectoryWarningCandidate a = rule.evaluate("CR:1002", abnormalDeviationTrack(), CBD).orElseThrow();
        // 同一小时内再判一次（样本时间不变）
        TrajectoryWarningCandidate b = rule.evaluate("CR:1002", abnormalDeviationTrack(), CBD).orElseThrow();
        assertEquals(a.getDedupKey(), b.getDedupKey());
        assertTrue(a.getDedupKey().contains("CR:1002"));
        assertTrue(a.getDedupKey().startsWith(TrajectoryRuleConfig.RULE_DEVIATION));
    }

    @Test
    @DisplayName("W-03 证据截断：超过 10 个采样点时按等距抽样，保留首末")
    void evidenceIsCappedAtTenPoints() {
        List<TrajectorySample> many = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            // 全部落在围栏外，保证命中偏离，同时样本足够多
            many.add(pointAtDistance(CBD, CBD.radiusM() + DEVIATION_M + 100d + i));
        }
        TrajectoryWarningCandidate c = rule.evaluate("CR:1", many, CBD).orElseThrow();
        assertEquals(TrajectoryWarningCandidate.MAX_EVIDENCE_POINTS, c.getEvidencePoints().size(),
                "证据点上限 10：告警要能人工复核，不是把整条轨迹塞进去");
        assertEquals(many.get(0).at(), c.getEvidencePoints().get(0).at(), "抽样要保留起点");
        assertEquals(many.get(many.size() - 1).at(),
                c.getEvidencePoints().get(c.getEvidencePoints().size() - 1).at(), "抽样要保留终点");
    }

    @Test
    @DisplayName("W-04 隐私：告警与证据点不含身份明文")
    void noIdentityPlaintextInWarning() {
        TrajectoryWarningCandidate c = rule.evaluate("CR:1002", abnormalDeviationTrack(), CBD).orElseThrow();
        // 结构里只有业务 id 与坐标/时间，没有任何姓名字段
        assertTrue(c.getSubjectId().startsWith("CR:"), "主体用图上的业务 id");
        for (Point p : c.getEvidencePoints()) {
            assertNotNull(p.at());
            assertTrue(Math.abs(p.lng()) <= 180 && Math.abs(p.lat()) <= 90);
        }
        String flat = c.getSubjectId() + c.getGeofence() + c.getDedupKey() + c.getSourceDetail();
        for (String banned : List.of("name", "phone", "mobile", "idCard", "身份证", "手机号")) {
            assertFalse(flat.toLowerCase().contains(banned.toLowerCase()), "告警串里不应出现 " + banned);
        }
        // 超速告警不带围栏：null 而不是占位串
        TrajectoryWarningCandidate speed = rule.evaluate("CR:1", abnormalSpeedTrack(), SUBURB).orElseThrow();
        assertNull(speed.getGeofence(), "超速不依赖围栏，字段留 null 而不是 UNKNOWN 占位");
    }

    // ---------------------------------------------------------------- 其它边界

    @Test
    @DisplayName("空输入与停用：返回空而不抛异常")
    void emptyOrDisabledReturnsEmpty() {
        assertTrue(rule.evaluate("CR:1", List.of(), CBD).isEmpty());
        assertTrue(rule.evaluate("CR:1", List.of(p("2026-11-26T01:00:00Z", 116.4, 39.9, 5d)), CBD).isEmpty(),
                "单点无法算隐含速度");
        TrajectoryAnomalyRule off = new TrajectoryAnomalyRule(
                new TrajectoryRuleConfig(500, 30, 1, 2000, 10, false));
        assertTrue(off.evaluate("CR:1", abnormalDeviationTrack(), CBD).isEmpty(), "规则停用时不产出告警");
    }

    @Test
    @DisplayName("阈值可配置：把偏离阈值调到 600m，原本的异常样本不再命中")
    void deviationThresholdIsConfigurable() {
        TrajectoryAnomalyRule loose = new TrajectoryAnomalyRule(
                new TrajectoryRuleConfig(600, 30, 1, 2000, 10, true));
        double outOfFence = maxOutOfFence(abnormalDeviationTrack(), CBD);
        assertTrue(rule.evaluate("CR:1", abnormalDeviationTrack(), CBD).isPresent());
        assertTrue(loose.evaluate("CR:1", abnormalDeviationTrack(), CBD).isEmpty(),
                "阈值放宽到 600m 后，出围栏约 " + Math.round(outOfFence) + "m 的样本不该再命中");
    }

    @Test
    @DisplayName("params_json 往返：写出的参数能被自己解析回来")
    void paramsJsonRoundTrip() {
        TrajectoryRuleConfig cfg = new TrajectoryRuleConfig(450, 25, 4, 1800, 8, true);
        // 门槛 4 也应原样往返
        TrajectoryRuleConfig parsed = TrajectoryRuleConfig.fromParamsJson(cfg.toParamsJson());
        assertEquals(450d, parsed.getDeviationM(), 1e-9);
        assertEquals(25d, parsed.getMaxSpeedMps(), 1e-9);
        assertEquals(4, parsed.getDeviationPoints());
        assertEquals(1800d, parsed.getDriftJumpM(), 1e-9);
        assertEquals(8d, parsed.getDriftWindowSeconds(), 1e-9);
        assertTrue(parsed.isEnabled());
        assertTrue(cfg.toParamsJson().contains(TrajectoryRuleConfig.SCORER), "参数串要带 scorer 版本标识");
    }

    @Test
    @DisplayName("构造校验：非法阈值直接拒绝，不静默取默认")
    void invalidConfigRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new TrajectoryRuleConfig(0, 30, 3, 2000, 10, true));
        assertThrows(IllegalArgumentException.class,
                () -> new TrajectoryRuleConfig(500, -1, 3, 2000, 10, true));
        assertThrows(IllegalArgumentException.class,
                () -> new TrajectoryRuleConfig(500, 30, 0, 2000, 10, true));
        assertThrows(IllegalArgumentException.class,
                () -> new TrajectoryRuleConfig(500, 30, -1, 2000, 10, true));
    }

    // ---------------------------------------------------------------- 标注数据直读

    /**
     * 直接读标注数据集逐条对账。
     *
     * <p>上面那些用例把样本抄进了代码，好处是能断具体数值；坏处是数据集改了测试不会红。
     * 这条用例专门盯"数据集与判定口径是否仍然一致"——阈值、标签、互斥隔离任何一项被改动，
     * 这里都会失败。
     */
    @Test
    @DisplayName("标注集 6 条：逐条复算与 verdict 一致，且两类互斥")
    void annotatedDatasetMatchesRule() throws Exception {
        String json = java.nio.file.Files.readString(
                java.nio.file.Path.of("../../config/engine/demo/trajectory-annotated.demo.json"));

        double devThreshold = numberAfter(json, "deviationMeters");
        double spdThreshold = numberAfter(json, "overspeedMps");
        assertEquals(DEVIATION_M, devThreshold, 1e-9, "数据集阈值应与默认口径一致");
        assertEquals(OVERSPEED_MPS, spdThreshold, 1e-9);

        List<Track> tracks = parseTracks(json);
        assertEquals(6, tracks.size(), "标注集应为 6 条轨迹");
        assertEquals(29, tracks.stream().mapToInt(t -> t.samples.size()).sum(), "样本点共 29 个");

        int checked = 0;
        for (Track track : tracks) {
            Geofence f = new Geofence(track.fenceCode, track.centerLng, track.centerLat, track.radiusM);
            Optional<TrajectoryWarningCandidate> hit = rule.evaluate(track.workerId, track.samples, f);
            boolean abnormal = "abnormal".equals(track.verdict);

            if ("deviation".equals(track.label)) {
                assertEquals(abnormal, hit.isPresent(),
                        track.workerId + " 偏离判定与标注不一致（verdict=" + track.verdict + "）");
                if (abnormal) {
                    assertEquals(TrajectoryRuleConfig.RULE_DEVIATION, hit.get().getRuleCode());
                }
                // 互斥隔离：偏离样本不得触发超速
                assertTrue(maxImpliedSpeed(track.samples) <= spdThreshold,
                        track.workerId + " 偏离样本速度越过了超速阈值，两类不再互斥");
            } else {
                assertEquals(abnormal, hit.isPresent(),
                        track.workerId + " 超速判定与标注不一致（verdict=" + track.verdict + "）");
                if (abnormal) {
                    assertEquals(TrajectoryRuleConfig.RULE_SPEED_JUMP, hit.get().getRuleCode());
                }
                assertTrue(maxOutOfFence(track.samples, f) <= devThreshold,
                        track.workerId + " 超速样本出围栏距离越过了偏离阈值，两类不再互斥");
            }
            checked++;
        }
        assertEquals(6, checked);
    }

    /** 标注集里的一条轨迹。 */
    private record Track(String workerId, String label, String verdict, String fenceCode,
                         double centerLng, double centerLat, double radiusM, List<TrajectorySample> samples) {
    }

    /**
     * 极简 JSON 读取：只覆盖标注集这个固定结构。
     *
     * <p>为什么不引 Jackson：realtime-core 是零框架依赖的领域模块，
     * 为一条测试用例把序列化库拖进来不划算。
     */
    private List<Track> parseTracks(String json) {
        List<Track> out = new ArrayList<>();
        int i = json.indexOf("\"tracks\"");
        while (true) {
            i = json.indexOf("\"workerId\"", i + 1);
            if (i < 0) {
                break;
            }
            String workerId = stringValue(json, i);
            int labelIdx = json.indexOf("\"label\"", i);
            String label = stringValue(json, labelIdx);
            int verdictIdx = json.indexOf("\"verdict\"", labelIdx);
            String verdict = stringValue(json, verdictIdx);
            int fenceIdx = json.indexOf("\"fence\"", verdictIdx);
            String fenceCode = stringValue(json, json.indexOf("\"code\"", fenceIdx));
            double centerLng = numberAt(json, json.indexOf("\"centerLng\"", fenceIdx));
            double centerLat = numberAt(json, json.indexOf("\"centerLat\"", fenceIdx));
            double radiusM = numberAt(json, json.indexOf("\"radiusM\"", fenceIdx));

            List<TrajectorySample> samples = new ArrayList<>();
            int samplesIdx = json.indexOf("\"samples\"", fenceIdx);
            int next = json.indexOf("\"workerId\"", samplesIdx);
            int end = next < 0 ? json.length() : next;
            int cursor = samplesIdx;
            while (true) {
                cursor = json.indexOf("\"at\"", cursor + 1);
                if (cursor < 0 || cursor > end) {
                    break;
                }
                Instant at = Instant.parse(stringValue(json, cursor));
                double lng = numberAt(json, json.indexOf("\"lng\"", cursor));
                double lat = numberAt(json, json.indexOf("\"lat\"", cursor));
                Double speed = numberAt(json, json.indexOf("\"speedMps\"", cursor));
                samples.add(new TrajectorySample(at, lng, lat, speed));
            }
            out.add(new Track(workerId, label, verdict, fenceCode, centerLng, centerLat, radiusM, samples));
            i = samplesIdx;
        }
        return out;
    }

    private String stringValue(String json, int keyIdx) {
        int colon = json.indexOf(':', keyIdx);
        int open = json.indexOf('"', colon + 1);
        int close = json.indexOf('"', open + 1);
        return json.substring(open + 1, close);
    }

    private double numberAt(String json, int keyIdx) {
        int colon = json.indexOf(':', keyIdx);
        int start = colon + 1;
        while (start < json.length() && " \t\r\n\"".indexOf(json.charAt(start)) >= 0) {
            start++;
        }
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || "-+.eE".indexOf(json.charAt(end)) >= 0)) {
            end++;
        }
        return Double.parseDouble(json.substring(start, end));
    }

    private double numberAfter(String json, String key) {
        return numberAt(json, json.indexOf("\"" + key + "\""));
    }

    // ---------------------------------------------------------------- 辅助

    /** 以围栏中心为原点，沿纬度方向偏移指定米数取一点（够用且不引入地理库）。 */
    private static TrajectorySample pointAtDistance(Geofence f, double meters) {
        double metersPerDegLat = Math.toRadians(1) * 6371000d;
        return new TrajectorySample(t("2026-11-26T04:00:00Z"), f.centerLng(),
                f.centerLat() + meters / metersPerDegLat, 5d);
    }

    private static double maxOutOfFence(List<TrajectorySample> samples, Geofence f) {
        double max = 0d;
        for (TrajectorySample s : samples) {
            double d = TrajectoryAnomalyRule.haversineM(f.centerLng(), f.centerLat(), s.lng(), s.lat()) - f.radiusM();
            max = Math.max(max, d);
        }
        return max;
    }

    private static double maxImpliedSpeed(List<TrajectorySample> samples) {
        double max = 0d;
        for (int i = 1; i < samples.size(); i++) {
            long ms = samples.get(i).at().toEpochMilli() - samples.get(i - 1).at().toEpochMilli();
            if (ms <= 0) {
                continue;
            }
            double m = TrajectoryAnomalyRule.haversineM(samples.get(i - 1).lng(), samples.get(i - 1).lat(),
                    samples.get(i).lng(), samples.get(i).lat());
            max = Math.max(max, m / (ms / 1000d));
        }
        return max;
    }

    // ---------------------------------------------------------------- 多边形围栏

    /**
     * 围栏在 centerLng/centerLat 附近取一个矩形多边形。
     *
     * <p>用矩形而不是任意多边形，是为了让"内/外/边界"三类的期望值可以手算出整数米，
     * 测试失败时能直接看出差在哪，不用反推投影近似。
     */
    private static Geofence rectFence(String code, double lng, double lat, double halfWidthM, double halfHeightM) {
        double mPerDegLat = Math.toRadians(1) * 6371000d;
        double mPerDegLng = mPerDegLat * Math.cos(Math.toRadians(lat));
        double dLat = halfHeightM / mPerDegLat;
        double dLng = halfWidthM / mPerDegLng;
        return Geofence.polygon(code, List.of(
                new Geofence.Vertex(lng - dLng, lat - dLat),
                new Geofence.Vertex(lng + dLng, lat - dLat),
                new Geofence.Vertex(lng + dLng, lat + dLat),
                new Geofence.Vertex(lng - dLng, lat + dLat)));
    }

    @Test
    @DisplayName("多边形围栏：内部偏移为负，且随距离单调")
    void polygonInsideIsNegative() {
        Geofence f = rectFence("GF_POLY", 116.4012, 39.9099, 500, 500);
        double atCenter = f.offsetM(116.4012, 39.9099);
        double nearEdge = f.offsetM(116.4012, 39.9099 + (400 / (Math.toRadians(1) * 6371000d)));
        assertTrue(atCenter < 0, "中心点在多边形内，偏移应为负，实际 " + atCenter);
        assertTrue(nearEdge < 0, "靠边但仍在内部，偏移仍为负，实际 " + nearEdge);
        assertTrue(Math.abs(nearEdge) < Math.abs(atCenter), "越靠边偏移绝对值越小：" + nearEdge + " vs " + atCenter);
    }

    @Test
    @DisplayName("多边形围栏：外部偏移为正，越过顶点与越过边都要能判出")
    void polygonOutsideIsPositive() {
        Geofence f = rectFence("GF_POLY", 116.4012, 39.9099, 500, 500);
        double mPerDegLat = Math.toRadians(1) * 6371000d;
        double outEdge = f.offsetM(116.4012, 39.9099 + (800 / mPerDegLat));
        double mPerDegLng = mPerDegLat * Math.cos(Math.toRadians(39.9099));
        double outCorner = f.offsetM(116.4012 + (900 / mPerDegLng), 39.9099 + (900 / mPerDegLat));
        assertTrue(outEdge > 0, "越过上边应为正，实际 " + outEdge);
        assertEquals(300d, outEdge, 5d, "越过 500m 半高 300m，偏移应约 300m");
        assertTrue(outCorner > 0, "越过对角顶点也应为正，实际 " + outCorner);
        assertTrue(outCorner > outEdge, "对角方向越得更远：" + outCorner + " vs " + outEdge);
    }

    @Test
    @DisplayName("多边形围栏：边界上的点按内部处理，偏移约为 0")
    void polygonBoundaryIsInside() {
        Geofence f = rectFence("GF_POLY", 116.4012, 39.9099, 500, 500);
        double mPerDegLat = Math.toRadians(1) * 6371000d;
        double onEdge = f.offsetM(116.4012, 39.9099 + (500 / mPerDegLat));
        assertTrue(onEdge <= 0, "恰在边上应判为内部（偏移不大于 0），实际 " + onEdge);
        assertEquals(0d, onEdge, 5d, "边界点偏移应约为 0");
    }

    @Test
    @DisplayName("多边形围栏：顶点少于 3 个直接拒绝，不静默退化")
    void polygonNeedsThreeVertices() {
        assertThrows(IllegalArgumentException.class, () -> Geofence.polygon("GF_BAD", List.of()));
        assertThrows(IllegalArgumentException.class, () -> Geofence.polygon("GF_BAD",
                List.of(new Geofence.Vertex(116.4, 39.9), new Geofence.Vertex(116.41, 39.9))));
    }

    @Test
    @DisplayName("两种围栏共存：同一批点，圆形判外、多边形判内")
    void circleAndPolygonCoexist() {
        // 圆形半径 300m；多边形是 500m 半宽的矩形，覆盖范围更大
        Geofence circle = fence("GF_CIRCLE", 116.4012, 39.9099, 300);
        Geofence poly = rectFence("GF_POLY", 116.4012, 39.9099, 500, 500);
        double mPerDegLat = Math.toRadians(1) * 6371000d;
        double lat400 = 39.9099 + (400 / mPerDegLat);

        assertTrue(circle.offsetM(116.4012, lat400) > 0, "距中心 400m 超出圆形 300m 半径");
        assertTrue(poly.offsetM(116.4012, lat400) < 0, "同一点仍落在 500m 半宽矩形内");
        assertFalse(circle.isPolygon());
        assertTrue(poly.isPolygon());
    }

    @Test
    @DisplayName("两种围栏共存：同一轨迹换围栏形状，只有偏离判定跟着变")
    void sameTrackDifferentFenceShape() {
        // 关键是把"越界"换算成"偏移超过 500m 阈值"：900m 距圆心、圆形半径 300m，
        // 偏移 600m 才真的过阈；只写"在圆外"是不够的，圆外 50m 也不该报偏离。
        Geofence circle = fence("GF_CIRCLE", 116.4012, 39.9099, 300);
        Geofence poly = rectFence("GF_POLY", 116.4012, 39.9099, 1500, 1500);
        List<TrajectorySample> track = List.of(
                pointAtDistance(circle, 0),
                pointAtDistance(circle, 600),
                pointAtDistance(circle, 900));

        assertTrue(rule.evaluate("CO5001", track, circle).isPresent(),
                "圆形 300m 下 900m 处偏移 600m 超过 500m 阈值，应命中偏离");
        assertTrue(rule.evaluate("CO5001", track, poly).isEmpty(),
                "同样三个点都在 1500m 半宽矩形内，偏移为负，不应命中偏离");
    }

    @Test
    @DisplayName("多边形围栏告警带完整围栏快照，顶点可回溯")
    void polygonWarningCarriesVertices() {
        Geofence poly = rectFence("GF_POLY", 116.4012, 39.9099, 300, 300);
        // 半宽 300m，点放到 900m，偏移 600m 才超过 500m 阈值
        List<TrajectorySample> track = List.of(
                pointAtDistance(poly, 0),
                pointAtDistance(poly, 900));
        TrajectoryWarningCandidate c = rule.evaluate("CO5001", track, poly).orElseThrow();
        assertEquals("GF_POLY", c.getGeofence().fenceCode());
        assertEquals(4, c.getGeofence().vertices().size(), "四个顶点要一并带进告警，否则事后无法复算");
        assertEquals(0d, c.getGeofence().radiusM(), 1e-9, "多边形围栏半径不参与判定，应为 0");
    }
}

