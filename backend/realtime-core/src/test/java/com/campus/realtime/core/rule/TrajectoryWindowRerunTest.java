package com.campus.realtime.core.rule;

import com.campus.realtime.core.rule.TrajectoryWarningCandidate.Geofence;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 按时间窗重跑（K-02）：指定窗口重算、幂等、不重复告警。
 *
 * <p>三条主线各有一组用例，互不替代：
 * <ul>
 *   <li><b>窗口裁剪</b>——证明"只算本窗的点"，跨窗的点不会把异常搬到隔壁窗口；</li>
 *   <li><b>幂等</b>——同一窗口跑两次，产出完全相同的去重键，不是"看起来一样"；</li>
 *   <li><b>不重复</b>——已发过的键命中后判 DUPLICATE 且不产出新告警。</li>
 * </ul>
 * 这三条任何一条缺失，重跑就可能变成"重复告警"或"把异常算到错误时段"，两种都在生产上很难回滚。
 */
class TrajectoryWindowRerunTest {

    private static final Geofence FENCE = new Geofence("GF_CBD_A", 116.4012, 39.9099, 500d);
    private static final double M_PER_DEG_LAT = 111320d;

    private final TrajectoryWindowRerun rerun = new TrajectoryWindowRerun(TrajectoryRuleConfig.defaults());

    // ---------------------------------------------------------------- 样本构造

    private static TrajectorySample p(String iso, double lng, double lat) {
        return new TrajectorySample(Instant.parse(iso), lng, lat, null);
    }

    private static Instant t(String iso) {
        return Instant.parse(iso);
    }

    /** 往正北偏移若干米（纬度方向），经度不动，方便心算距离。 */
    private static double northMeters(double baseLat, double meters) {
        return baseLat + meters / M_PER_DEG_LAT;
    }

    /**
     * 偏离轨迹：10:00–10:06，最后一点出围栏 736m（&gt; 500m 阈值），
     * 隐含速度约 3.4mps 远低于 30mps，因此只命中偏离、不命中超速。
     */
    private List<TrajectorySample> deviationTrack() {
        return List.of(
                p("2026-11-26T02:00:00Z", 116.4012, 39.9099),
                p("2026-11-26T02:02:00Z", 116.4012, northMeters(39.9099, 412)),
                p("2026-11-26T02:04:00Z", 116.4012, northMeters(39.9099, 824)),
                p("2026-11-26T02:06:00Z", 116.4012, northMeters(39.9099, 1236)));
    }

    /** 正常轨迹：留在围栏内，速度 5mps。 */
    private List<TrajectorySample> normalTrack(String fromIso) {
        Instant base = Instant.parse(fromIso);
        return List.of(
                new TrajectorySample(base, 116.4012, 39.9099, 5d),
                new TrajectorySample(base.plusSeconds(10), 116.4016, 39.9102, 5d),
                new TrajectorySample(base.plusSeconds(20), 116.4020, 39.9105, 5d));
    }

    // ---------------------------------------------------------------- 窗口裁剪

    @Test
    @DisplayName("指定窗口只算本窗的点：异常所在窗口判 NEW，隔壁窗口判 NOT_ANOMALY")
    void rerunOnlyCountsSamplesInsideWindow() {
        List<TrajectorySample> track = deviationTrack();

        TrajectoryWindowRerun.Outcome hit = rerun.rerun("CO5001", track,
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of());
        assertEquals(TrajectoryWindowRerun.Outcome.Status.NEW, hit.getStatus(), "本窗应重算出偏离异常");
        assertNotNull(hit.getCandidate());
        assertEquals("TRAJECTORY_DEVIATION", hit.getCandidate().getRuleCode());
        assertEquals(4, hit.getSampleCount(), "窗口内应有 4 个点");

        // 关键反样本：如果不裁点、直接把整天数据喂进去，这段"正常"窗口会因为前面的偏离点而误报
        TrajectoryWindowRerun.Outcome quiet = rerun.rerun("CO5001", track,
                t("2026-11-26T02:10:00Z"), t("2026-11-26T02:20:00Z"), FENCE, Set.of());
        assertEquals(TrajectoryWindowRerun.Outcome.Status.NOT_ANOMALY, quiet.getStatus(),
                "隔壁窗口不应继承上一个窗口的异常");
        assertNull(quiet.getCandidate());
        assertEquals(0, quiet.getSampleCount());
    }

    @Test
    @DisplayName("窗口左闭右开：from 边界上的点算本窗，to 边界上的点算下一窗")
    void windowIsHalfOpen() {
        // 一个点恰在 02:10:00（本窗右界），另一个恰在 02:00:00（本窗左界）
        List<TrajectorySample> track = List.of(
                p("2026-11-26T02:00:00Z", 116.4012, 39.9099),
                p("2026-11-26T02:10:00Z", 116.4012, 39.9099));

        TrajectoryWindowRerun.Outcome first = rerun.rerun("CO5001", track,
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of());
        assertEquals(1, first.getSampleCount(), "右界点不属于本窗，本窗只剩左界那一个点");
        assertEquals(TrajectoryWindowRerun.Outcome.Status.NOT_ANOMALY, first.getStatus(), "单点无法判定");

        TrajectoryWindowRerun.Outcome second = rerun.rerun("CO5001", track,
                t("2026-11-26T02:10:00Z"), t("2026-11-26T02:20:00Z"), FENCE, Set.of());
        assertEquals(1, second.getSampleCount(), "左界点属于本窗");
        assertEquals(TrajectoryWindowRerun.Outcome.Status.NOT_ANOMALY, second.getStatus());
    }

    @Test
    @DisplayName("相邻窗口同一条轨迹的采样点不重复计入")
    void adjacentWindowsDoNotOverlap() {
        List<TrajectorySample> track = deviationTrack();
        assertEquals(4, TrajectoryWindowRerun.slice(track,
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z")).size());
        assertEquals(0, TrajectoryWindowRerun.slice(track,
                t("2026-11-26T02:10:00Z"), t("2026-11-26T02:20:00Z")).size());
    }

    @Test
    @DisplayName("乱序输入先排序再判定（位置源批次顺序不保证单调）")
    void unsortedSamplesAreOrdered() {
        List<TrajectorySample> shuffled = List.of(
                p("2026-11-26T02:06:00Z", 116.4012, northMeters(39.9099, 1236)),
                p("2026-11-26T02:00:00Z", 116.4012, 39.9099),
                p("2026-11-26T02:04:00Z", 116.4012, northMeters(39.9099, 824)));

        TrajectoryWindowRerun.Outcome out = rerun.rerun("CO5001", shuffled,
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of());
        // 乱序不排序时隐含速度会出现负值，偏离仍可能命中但超速/证据点顺序会错
        assertEquals(TrajectoryWindowRerun.Outcome.Status.NEW, out.getStatus());
        List<TrajectoryWarningCandidate.Point> pts = out.getCandidate().getEvidencePoints();
        for (int i = 1; i < pts.size(); i++) {
            assertFalse(pts.get(i).at().isBefore(pts.get(i - 1).at()), "证据点必须按时间升序");
        }
    }

    // ---------------------------------------------------------------- 两类异常都能重算

    @Test
    @DisplayName("超速也能按窗口重算：10 秒 1200m 判 TRAJECTORY_SPEED_JUMP")
    void rerunCoversSpeedJump() {
        List<TrajectorySample> fast = List.of(
                p("2026-11-26T02:00:00Z", 116.4012, 39.9099),
                p("2026-11-26T02:00:10Z", 116.4012, northMeters(39.9099, 1200)));

        TrajectoryWindowRerun.Outcome out = rerun.rerun("CO5009", fast,
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of());
        assertEquals(TrajectoryWindowRerun.Outcome.Status.NEW, out.getStatus());
        assertEquals("TRAJECTORY_SPEED_JUMP", out.getCandidate().getRuleCode());
        // 1200m < driftJumpM(2000m)，所以不是漂移降级，是真的超速
        assertFalse(out.getCandidate().getSpeed().suspectedDrift());
    }

    @Test
    @DisplayName("围栏为 null 时只判超速，不因缺围栏而报偏离")
    void nullFenceSkipsDeviation() {
        TrajectoryWindowRerun.Outcome out = rerun.rerun("CO5001", deviationTrack(),
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), null, Set.of());
        assertEquals(TrajectoryWindowRerun.Outcome.Status.NOT_ANOMALY, out.getStatus());
        assertNull(out.getCandidate());
    }

    // ---------------------------------------------------------------- 幂等

    @Test
    @DisplayName("同一窗口重跑两次产出去重键完全一致（幂等的前提）")
    void rerunIsIdempotent() {
        List<TrajectorySample> track = deviationTrack();

        TrajectoryWindowRerun.Outcome first = rerun.rerun("CO5001", track,
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of());
        TrajectoryWindowRerun.Outcome second = new TrajectoryWindowRerun(TrajectoryRuleConfig.defaults())
                .rerun("CO5001", track,
                        t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of());

        assertEquals(first.getCandidate().getDedupKey(), second.getCandidate().getDedupKey(),
                "两次重跑必须给出同一个去重键，否则去重形同虚设");
        assertEquals(first.getCandidate().getLevel(), second.getCandidate().getLevel());
        assertEquals(first.getSampleCount(), second.getSampleCount());
    }

    @Test
    @DisplayName("重跑产出的键与在线判定同一套格式（不发明第二套键）")
    void rerunReusesOnlineDedupKey() {
        List<TrajectorySample> track = deviationTrack();
        TrajectoryWarningCandidate online = new TrajectoryAnomalyRule(TrajectoryRuleConfig.defaults())
                .evaluate("CO5001", track, FENCE).orElseThrow();

        TrajectoryWindowRerun.Outcome offline = rerun.rerun("CO5001", track,
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of());

        assertEquals(online.getDedupKey(), offline.getCandidate().getDedupKey(),
                "在线与重跑必须共用一套去重键格式");
    }

    @Test
    @DisplayName("小时桶按东八区切分（写成 UTC 会让跨时区对账错一小时）")
    void hourBucketUsesShanghaiZone() {
        // 02:00Z = 东八区 10:00，桶必须是 2026112610 而不是 2026112602
        assertEquals("2026112610", TrajectoryWindowRerun.hourBucket(t("2026-11-26T02:00:00Z")));
        // 16:30Z = 次日 00:30（东八区），跨日边界
        assertEquals("2026112700", TrajectoryWindowRerun.hourBucket(t("2026-11-26T16:30:00Z")));
    }

    // ---------------------------------------------------------------- 不重复告警

    @Test
    @DisplayName("去重键已发过 → 判 DUPLICATE，不产出新告警")
    void alreadyIssuedBecomesDuplicate() {
        List<TrajectorySample> track = deviationTrack();
        String issued = new TrajectoryAnomalyRule(TrajectoryRuleConfig.defaults())
                .evaluate("CO5001", track, FENCE).orElseThrow().getDedupKey();

        TrajectoryWindowRerun.Outcome out = rerun.rerun("CO5001", track,
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of(issued));

        assertEquals(TrajectoryWindowRerun.Outcome.Status.DUPLICATE, out.getStatus());
        assertTrue(out.isDuplicate());
        assertFalse(out.isNew(), "已告警过就不该再算新告警");
        // 候选仍带出来：重标定时要看"这条被去重的是哪条"
        assertNotNull(out.getCandidate());
    }

    @Test
    @DisplayName("换主体则键不同 → 不算重复（去重按主体隔离）")
    void dedupIsPerSubject() {
        List<TrajectorySample> track = deviationTrack();
        String otherSubjectKey = new TrajectoryAnomalyRule(TrajectoryRuleConfig.defaults())
                .evaluate("CO9999", track, FENCE).orElseThrow().getDedupKey();

        TrajectoryWindowRerun.Outcome out = rerun.rerun("CO5001", track,
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of(otherSubjectKey));

        assertEquals(TrajectoryWindowRerun.Outcome.Status.NEW, out.getStatus(),
                "别的主体的已发键不该挡住本主体");
    }

    @Test
    @DisplayName("批量重跑：只把 NEW 算新告警，DUPLICATE 单独计数")
    void batchReportSeparatesNewFromDuplicate() {
        List<String> subjects = List.of("CO5001", "CO5002", "CO5003");
        Map<String, List<TrajectorySample>> tracks = new LinkedHashMap<>();
        tracks.put("CO5001", deviationTrack());
        tracks.put("CO5002", deviationTrack());
        tracks.put("CO5003", normalTrack("2026-11-26T02:00:00Z"));

        Map<String, Geofence> fences = new LinkedHashMap<>();
        fences.put("CO5001", FENCE);
        fences.put("CO5002", FENCE);
        fences.put("CO5003", FENCE);

        // CO5001 已告警过，另两个没有
        String issued = new TrajectoryAnomalyRule(TrajectoryRuleConfig.defaults())
                .evaluate("CO5001", deviationTrack(), FENCE).orElseThrow().getDedupKey();

        TrajectoryWindowRerun.Report report = rerun.rerunAll(subjects, tracks,
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), fences, Set.of(issued));

        Map<String, Integer> counts = report.counts();
        assertEquals(1, counts.get("NEW"), "只有 CO5002 是新告警");
        assertEquals(1, counts.get("DUPLICATE"), "CO5001 已告警过");
        assertEquals(1, counts.get("NOT_ANOMALY"), "CO5003 本窗无异常");

        assertEquals(1, report.newOutcomes().size());
        assertEquals("CO5002", report.newOutcomes().get(0).getSubjectId());
    }

    @Test
    @DisplayName("Report 产出的键并入下次重跑后，第二次全为 DUPLICATE（闭环幂等）")
    void secondRoundIsAllDuplicate() {
        List<String> subjects = List.of("CO5001", "CO5002");
        Map<String, List<TrajectorySample>> tracks = new LinkedHashMap<>();
        tracks.put("CO5001", deviationTrack());
        tracks.put("CO5002", deviationTrack());
        Map<String, Geofence> fences = new LinkedHashMap<>();
        fences.put("CO5001", FENCE);
        fences.put("CO5002", FENCE);

        Instant from = t("2026-11-26T02:00:00Z");
        Instant to = t("2026-11-26T02:10:00Z");

        TrajectoryWindowRerun.Report first = rerun.rerunAll(subjects, tracks, from, to, fences, Set.of());
        assertEquals(2, first.counts().get("NEW"));

        Set<String> issued = new LinkedHashSet<>(first.producedDedupKeys());
        TrajectoryWindowRerun.Report second = rerun.rerunAll(subjects, tracks, from, to, fences, issued);

        assertEquals(0, second.counts().get("NEW"), "第二轮不该再产出新告警");
        assertEquals(2, second.counts().get("DUPLICATE"));
        assertTrue(second.newOutcomes().isEmpty());
        // 键集合稳定：两轮产出的键完全一致，说明没有随时间漂移
        assertEquals(issued, second.producedDedupKeys());
    }

    // ---------------------------------------------------------------- 参数边界

    @Test
    @DisplayName("空窗与倒置窗直接报错，不静默返回「没问题」")
    void invalidWindowFailsFast() {
        List<TrajectorySample> track = deviationTrack();
        assertThrows(IllegalArgumentException.class, () -> rerun.rerun("CO5001", track,
                t("2026-11-26T02:10:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of()),
                "零宽窗口必须报错");
        assertThrows(IllegalArgumentException.class, () -> rerun.rerun("CO5001", track,
                t("2026-11-26T02:10:00Z"), t("2026-11-26T02:00:00Z"), FENCE, Set.of()),
                "倒置窗口必须报错");
    }

    @Test
    @DisplayName("主体 id 为空报错；点不足两个判 NOT_ANOMALY 而不是异常")
    void emptySubjectAndSparseSamples() {
        assertThrows(IllegalArgumentException.class, () -> rerun.rerun("  ", deviationTrack(),
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of()));

        TrajectoryWindowRerun.Outcome out = rerun.rerun("CO5001",
                List.of(p("2026-11-26T02:00:00Z", 116.4012, 39.9099)),
                t("2026-11-26T02:00:00Z"), t("2026-11-26T02:10:00Z"), FENCE, Set.of());
        assertEquals(TrajectoryWindowRerun.Outcome.Status.NOT_ANOMALY, out.getStatus());
        assertTrue(out.getReason().contains("不足"));
    }

    @Test
    @DisplayName("窗口内无任何点也判 NOT_ANOMALY（不是抛错）")
    void fullyEmptyWindowIsNotAnomaly() {
        TrajectoryWindowRerun.Outcome out = rerun.rerun("CO5001", deviationTrack(),
                t("2026-11-26T05:00:00Z"), t("2026-11-26T05:10:00Z"), FENCE, Set.of());
        assertEquals(TrajectoryWindowRerun.Outcome.Status.NOT_ANOMALY, out.getStatus());
        assertEquals(0, out.getSampleCount());
    }
}
