package com.campus.realtime.core.rule;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 轨迹异常判定：偏离轨迹与超速跳跃两类（docs/第六轮时空轨迹异常检测设计.md §1.1/§1.2）。
 *
 * <p>纯函数，不依赖 Spring / Flink / 数据库：判定口径要能被单测逐条对账，
 * 掺进框架依赖后边界用例就只能靠"跑起来看看"。
 *
 * <h3>偏离（DEVIATION）</h3>
 * 连续 {@code deviationPoints} 个点都落在围栏外（点到围栏边界的偏移 &gt; {@code deviationM}）
 * 才命中。单点越界不算：GPS 抖动每天都在发生，按单点判会把正常绕行全部报成异常。
 *
 * <p>围栏有两种形状：圆形（半径）与多边形（顶点序列）。偏移统一由
 * {@link TrajectoryWarningCandidate.Geofence#offsetM} 计算，内部为负、外部为正，
 * 判定逻辑对形状无感知。
 *
 * <h3>超速（SPEED_JUMP）</h3>
 * 相邻两点隐含速度 {@code distance / deltaSeconds > maxSpeedMps} 命中。
 * <b>但对"短间隔大位移"要先判定位漂移</b>：位移 &gt; {@code driftJumpM} 且间隔 &lt;
 * {@code driftWindowSeconds} 时标 {@code suspectedDrift}，降为 LOW 并不算违规——
 * 一次 GPS 冷启动跳点如果报成 HIGH，运营看两天就不看告警了。
 *
 * <p>两类互斥隔离是标注数据的约束（偏离样本速度 &lt; 30mps、超速样本偏移 &lt; 500m），
 * 本类不做互斥，只按各自口径判定；隔离性由样本本身保证，测试里逐条验证。
 */
public final class TrajectoryAnomalyRule {

    /** 与标注数据一致：时间按东八区展示，内部一律用 Instant 比较。 */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter KEY_TIME = DateTimeFormatter.ofPattern("yyyyMMddHH")
            .withZone(ZONE);
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(ZONE);

    /** 地球半径（米），与标注自检脚本同一取值，两边算出的距离才对得上。 */
    private static final double EARTH_RADIUS_M = 6371000d;

    private final TrajectoryRuleConfig config;

    public TrajectoryAnomalyRule(TrajectoryRuleConfig config) {
        this.config = config;
    }

    /**
     * 判定一条轨迹。
     *
     * @param subjectId 主体业务 id（图上的 courierId），告警里只带这个，不带身份明文
     * @param samples   采样点，按时间升序；少于 2 个点直接返回空
     * @param fence     围栏快照，null 表示该轨迹不参与偏离判定
     * @return 命中时返回告警候选：先判超速（更严重的物理违规优先），再判偏离
     */
    public Optional<TrajectoryWarningCandidate> evaluate(String subjectId, List<TrajectorySample> samples,
                                                         TrajectoryWarningCandidate.Geofence fence) {
        return evaluate(subjectId, samples, fence, true);
    }

    /**
     * 判定一条轨迹，带上位置源健康状态。
     *
     * <p><b>位置源不健康时四类全部静默</b>，一条都不发。缺位置数据时说"轨迹异常"是编造事实：
     * 判不出来的那段时间里，人可能一直在正常路线，只是没上报。这条纪律在第六轮已定，
     * 这里用参数而不是在调用方分支——放在调用方就一定会有人漏掉一处。
     *
     * <p>静默不等于无事发生：运维告警由上层按 {@code available()=false} 单独发一条，
     * 与本方法无关。本方法只保证不产出业务告警。
     */
    public Optional<TrajectoryWarningCandidate> evaluate(String subjectId, List<TrajectorySample> samples,
                                                         TrajectoryWarningCandidate.Geofence fence,
                                                         boolean sourceHealthy) {
        if (!sourceHealthy) {
            return Optional.empty();
        }
        if (!config.isEnabled() || subjectId == null || samples == null || samples.size() < 2) {
            return Optional.empty();
        }
        List<TrajectorySample> ordered = new ArrayList<>(samples);
        ordered.sort((a, b) -> a.at().compareTo(b.at()));

        Optional<TrajectoryWarningCandidate> speed = evaluateSpeed(subjectId, ordered);
        if (speed.isPresent()) {
            return speed;
        }
        // 优先级：超速 > 偏离 > 滞留。
        //
        // 越界（BREACH）不在这条链路上，见 {@link #evaluateBreach}：它与偏离是
        // 同一批数据上的两种口径，串在一条链上必然互相遮蔽——偏离先命中就永远
        // 看不到越界，越界先命中又会把既有偏离样本改写类别。两条独立入口，
        // 由调用方按场景取，判定逻辑才各自可测。
        Optional<TrajectoryWarningCandidate> deviation = evaluateDeviation(subjectId, ordered, fence);
        if (deviation.isPresent()) {
            return deviation;
        }
        return evaluateDwell(subjectId, ordered, fence);
    }

    /**
     * 反复横跳判定：同一围栏在观察窗内进出次数超过上限。
     *
     * <p>为什么单独一个入口：横跳的数据来源是进出事件序列，不是轨迹点采样——
     * 用采样点去推"进出了几次"在采样稀疏时必然漏计，而事件是位置服务明确发出的。
     * 因此本方法不吃 samples，只吃 enter/exit 事件时刻。
     *
     * @param enterTimes 进入时刻
     * @param exitTimes  离开时刻
     * @return 命中时返回 FLAP 类告警
     */
    public Optional<TrajectoryWarningCandidate> evaluateFlap(String subjectId, String fenceCode,
                                                             List<Instant> enterTimes, List<Instant> exitTimes,
                                                             boolean sourceHealthy) {
        if (!sourceHealthy || !config.isEnabled() || subjectId == null || fenceCode == null) {
            return Optional.empty();
        }
        List<Instant> events = new ArrayList<>();
        if (enterTimes != null) {
            events.addAll(enterTimes);
        }
        if (exitTimes != null) {
            events.addAll(exitTimes);
        }
        if (events.size() < config.getFlapLimit() + 1) {
            // 次数本身不够，无论窗口多大都不可能超限
            return Optional.empty();
        }
        events.sort(Instant::compareTo);

        // 滑动窗口：窗口长度固定，左端随右端推进。取窗口内事件数最多的那一段，
        // 不做"全局固定切分"——固定切分会让跨切分点的密集进出被劈成两半各自不触发。
        int[] window = maxEventWindow(events, config.getFlapWindowSeconds());
        int count = window[1];
        if (count <= config.getFlapLimit()) {
            return Optional.empty();
        }
        Instant from = events.get(window[0]);
        Instant to = events.get(window[0] + count - 1);

        int enters = countOfWithin(enterTimes, from, to);
        int exits = countOfWithin(exitTimes, from, to);

        return Optional.of(TrajectoryWarningCandidate
                .builder(TrajectoryRuleConfig.RULE_GEOFENCE_ANOMALY, "COURIER", subjectId)
                .level("MEDIUM")
                .occurredAt(to)
                .window(from, to)
                .geofence(new TrajectoryWarningCandidate.Geofence(fenceCode, 0d, 0d, 0d))
                .geofenceAnomaly(new TrajectoryWarningCandidate.GeofenceAnomaly(
                        "FLAP", fenceCode, 0d, enters, exits))
                .source("trident", "geofence events=" + events.size())
                .dedupKey(TrajectoryRuleConfig.RULE_GEOFENCE_ANOMALY + "|" + subjectId + "|" + fenceCode
                        + "|FLAP|" + KEY_TIME.format(to))
                .build());
    }

    /** 返回 {窗口起点下标, 窗口内事件数}；空输入返回 {0,0}。 */
    private static int[] maxEventWindow(List<Instant> sorted, double windowSeconds) {
        int bestStart = 0;
        int bestCount = 0;
        int left = 0;
        for (int right = 0; right < sorted.size(); right++) {
            Instant limit = sorted.get(right).minusMillis((long) (windowSeconds * 1000d));
            while (sorted.get(left).isBefore(limit)) {
                left++;
            }
            int count = right - left + 1;
            if (count > bestCount) {
                bestCount = count;
                bestStart = left;
            }
        }
        return new int[]{bestStart, bestCount};
    }

    private static int countOfWithin(List<Instant> times, Instant from, Instant to) {
        if (times == null) {
            return 0;
        }
        int n = 0;
        for (Instant t : times) {
            if (t != null && !t.isBefore(from) && !t.isAfter(to)) {
                n++;
            }
        }
        return n;
    }

    // ---------------------------------------------------------------- 超速

    private Optional<TrajectoryWarningCandidate> evaluateSpeed(String subjectId, List<TrajectorySample> ordered) {
        double maxSpeed = 0d;
        TrajectorySample worstFrom = null;
        TrajectorySample worstTo = null;
        boolean driftOnly = false;

        for (int i = 1; i < ordered.size(); i++) {
            TrajectorySample prev = ordered.get(i - 1);
            TrajectorySample cur = ordered.get(i);
            double deltaSeconds = Duration.between(prev.at(), cur.at()).toMillis() / 1000d;
            if (deltaSeconds <= 0) {
                continue;
            }
            double distance = haversineM(prev.lng(), prev.lat(), cur.lng(), cur.lat());
            double implied = distance / deltaSeconds;
            if (implied <= config.getMaxSpeedMps()) {
                continue;
            }
            // 短间隔大位移更像坐标跳变：标漂移、降级，不直接算违规
            boolean drift = distance > config.getDriftJumpM() && deltaSeconds < config.getDriftWindowSeconds();
            if (drift) {
                driftOnly = true;
                continue;
            }
            if (implied > maxSpeed) {
                maxSpeed = implied;
                worstFrom = prev;
                worstTo = cur;
            }
        }

        if (worstTo == null) {
            if (!driftOnly) {
                return Optional.empty();
            }
            // 只有漂移、没有真实超速段：给出低优先级告警，供数据质量排查，不当违规
            TrajectorySample last = ordered.get(ordered.size() - 1);
            return Optional.of(buildSpeed(subjectId, ordered, last.at(),
                    new TrajectoryWarningCandidate.Speed(0d, config.getMaxSpeedMps(), true), "LOW"));
        }

        // 分档：超过阈值 50% 以上算 HIGH，否则 MEDIUM
        String level = maxSpeed > config.getMaxSpeedMps() * 1.5d ? "HIGH" : "MEDIUM";
        TrajectoryWarningCandidate.Speed evidence =
                new TrajectoryWarningCandidate.Speed(round(maxSpeed), config.getMaxSpeedMps(), false);
        return Optional.of(buildSpeed(subjectId, ordered, worstTo.at(), evidence, level));
    }

    private TrajectoryWarningCandidate buildSpeed(String subjectId, List<TrajectorySample> ordered,
                                                  Instant occurredAt, TrajectoryWarningCandidate.Speed speed,
                                                  String level) {
        return TrajectoryWarningCandidate.builder(TrajectoryRuleConfig.RULE_SPEED_JUMP, "COURIER", subjectId)
                .level(level)
                .occurredAt(occurredAt)
                .window(ordered.get(0).at(), occurredAt)
                .speed(speed)
                .evidence(toPoints(ordered))
                .source("trident", "trajectory samples=" + ordered.size())
                .dedupKey(TrajectoryRuleConfig.RULE_SPEED_JUMP + "|" + subjectId + "|" + KEY_TIME.format(occurredAt))
                .build();
    }

    // ---------------------------------------------------------------- 偏离

    private Optional<TrajectoryWarningCandidate> evaluateDeviation(String subjectId, List<TrajectorySample> ordered,
                                                                   TrajectoryWarningCandidate.Geofence fence) {
        if (fence == null) {
            return Optional.empty();
        }
        int consecutive = 0;
        int maxConsecutive = 0;
        double maxDistance = 0d;
        Instant since = null;
        int pointsOut = 0;

        for (TrajectorySample s : ordered) {
            // 圆形与多边形共用同一口径：offsetM 内部按形状分派，判定这里不分支。
            // 这样加一种围栏形状不需要动判定逻辑，也不会漏改其中一处。
            double offset = fence.offsetM(s.lng(), s.lat());
            if (offset > config.getDeviationM()) {
                pointsOut++;
                consecutive++;
                maxConsecutive = Math.max(maxConsecutive, consecutive);
                if (offset > maxDistance) {
                    maxDistance = offset;
                }
                if (since == null) {
                    since = s.at();
                }
            } else {
                // 回到围栏内就重新计数：偏离要求"连续"，中间回一次就不该连坐
                consecutive = 0;
                since = null;
            }
        }

        if (maxConsecutive < config.getDeviationPoints()) {
            return Optional.empty();
        }
        TrajectoryWarningCandidate.Deviation deviation = new TrajectoryWarningCandidate.Deviation(
                round(maxDistance), pointsOut, config.getDeviationM());
        return Optional.of(TrajectoryWarningCandidate
                .builder(TrajectoryRuleConfig.RULE_DEVIATION, "COURIER", subjectId)
                .level("HIGH")
                .occurredAt(ordered.get(ordered.size() - 1).at())
                .window(since, ordered.get(ordered.size() - 1).at())
                .geofence(fence)
                .deviation(deviation)
                .evidence(toPoints(ordered))
                .source("trident", "trajectory samples=" + ordered.size())
                .dedupKey(TrajectoryRuleConfig.RULE_DEVIATION + "|" + subjectId + "|" + fence.fenceCode()
                        + "|" + KEY_TIME.format(ordered.get(ordered.size() - 1).at()))
                .build());
    }

    // ---------------------------------------------------------------- 越界

    /**
     * 越界判定：围栏边仍有效（{@code validTo} 为空）而当前点已在围栏外。
     *
     * <p>与偏离的区别是<b>连续点数要求</b>而不是距离阈值：两者共用 {@code deviationM}，
     * 因为"出围栏多远算真的出去了"是同一个物理问题，用两个数只会在调参时互相打架。
     * 偏离要求连续 {@code deviationPoints} 个点都出界（默认 1，即单点也报）；
     * 越界只看最后一个点。
     *
     * <p>那越界还有什么用：它管的是"轨迹末尾出界、但历史点没有连续出界"的那类，
     * 典型是数据流刚断开又恢复、或围栏配置本身过期。此时偏离因连续点数不够而不命中，
     * 而 LOCATED_IN 边仍声称人在围栏内——这个矛盾需要单独暴露，否则一条
     * {@code validTo} 忘了关的围栏会一直错下去而没有任何信号。
     *
     * <p>同理不能把阈值降到 1 米：既有口径里 {@code deviationM} 以下视为路径波动，
     * 越界若按 1 米判，贴边行驶会天天报，而"贴边"本身是正常行为。
     *
     * <p>独立入口而不是串进 {@link #evaluate}：两者对同一批点给出不同读法，
     * 串起来前者会盖住后者。需要"关系一致性核查"的调用方单独取本方法。
     */
    public Optional<TrajectoryWarningCandidate> evaluateBreach(String subjectId, List<TrajectorySample> samples,
                                                                TrajectoryWarningCandidate.Geofence fence,
                                                                boolean sourceHealthy) {
        if (!sourceHealthy || !config.isEnabled() || subjectId == null
                || samples == null || samples.isEmpty() || fence == null) {
            return Optional.empty();
        }
        List<TrajectorySample> ordered = new ArrayList<>(samples);
        ordered.sort((a, b) -> a.at().compareTo(b.at()));
        TrajectorySample last = ordered.get(ordered.size() - 1);
        double offset = fence.offsetM(last.lng(), last.lat());
        if (offset <= config.getDeviationM()) {
            return Optional.empty();
        }
        return Optional.of(TrajectoryWarningCandidate
                .builder(TrajectoryRuleConfig.RULE_GEOFENCE_ANOMALY, "COURIER", subjectId)
                .level(offset > config.getDeviationM() * 2d ? "HIGH" : "MEDIUM")
                .occurredAt(last.at())
                .window(last.at(), last.at())
                .geofence(fence)
                .geofenceAnomaly(new TrajectoryWarningCandidate.GeofenceAnomaly(
                        "BREACH", fence.fenceCode(), round(offset), 0, 0))
                .evidence(toPoints(ordered))
                .source("trident", "locate_in validTo=null offset=" + round(offset))
                .dedupKey(TrajectoryRuleConfig.RULE_GEOFENCE_ANOMALY + "|" + subjectId + "|"
                        + fence.fenceCode() + "|BREACH|" + KEY_TIME.format(last.at()))
                .build());
    }

    // ---------------------------------------------------------------- 滞留

    /**
     * 长时间滞留：一段连续点的包围半径小于阈值、且首末时刻之差超过阈值。
     *
     * <p><b>只报围栏外的滞留</b>，围栏内的不报。这条边界必须写死在代码里，
     * 否则一定会有人把它和 {@code GEOFENCE_EXIT} 事件里的 {@code dwellSeconds} 合并：
     * 那个字段是"在围栏里待了多久"，属于正常作业时长（等人、卸货），报出来全是噪声；
     * 本规则问的是"在围栏外的某个地方待了太久"，后者才值得核。
     * 两者口径不重叠：一个以围栏为界，一个以围栏外为前提。
     *
     * <p>为什么用包围半径而不是网格：网格有固定边界，一次跨格的停留会被切成两段，
     * 每段时长都不够，于是永远不触发。包围半径只取决于这批点自己，与坐标系无关。
     *
     * <p>实现上对每个起点向后扩张，遇到第一个"加上它半径就超限"的点即停止——
     * 这是滑动窗口而不是贪心分段：需要在任意子段上都能找到命中，
     * 而固定分段会让跨分段的停留漏报。
     */
    private Optional<TrajectoryWarningCandidate> evaluateDwell(String subjectId, List<TrajectorySample> ordered,
                                                                TrajectoryWarningCandidate.Geofence fence) {
        int bestFrom = -1;
        int bestTo = -1;
        double bestRadius = 0d;
        double bestSeconds = 0d;

        for (int from = 0; from < ordered.size() - 1; from++) {
            int to = from;
            double radius = 0d;
            // 向后扩张；半径一旦超限，再往后扩只会更大，直接停
            for (int next = from + 1; next < ordered.size(); next++) {
                double candidate = enclosingRadius(ordered, from, next);
                if (candidate > config.getDwellRadiusM()) {
                    break;
                }
                radius = candidate;
                to = next;
            }
            if (to <= from) {
                continue;
            }
            double seconds = Duration.between(ordered.get(from).at(), ordered.get(to).at()).toMillis() / 1000d;
            if (seconds <= config.getDwellSeconds()) {
                continue;
            }
            // 取时长最长的那一段；同长取半径更小的（停得越集中越像真停留）
            if (seconds > bestSeconds || (seconds == bestSeconds && radius < bestRadius)) {
                bestFrom = from;
                bestTo = to;
                bestRadius = radius;
                bestSeconds = seconds;
            }
        }

        if (bestFrom < 0) {
            return Optional.empty();
        }

        // 围栏内滞留不报：这里的围栏指的是轨迹所绑定的作业围栏
        if (fence != null) {
            double maxOffsetInside = Double.NEGATIVE_INFINITY;
            for (int i = bestFrom; i <= bestTo; i++) {
                TrajectorySample s = ordered.get(i);
                maxOffsetInside = Math.max(maxOffsetInside, fence.offsetM(s.lng(), s.lat()));
            }
            if (maxOffsetInside <= 0d) {
                // 整段都在围栏内：交给 GEOFENCE_EXIT 的 dwellSeconds 口径，本规则不重复报
                return Optional.empty();
            }
        }

        TrajectorySample first = ordered.get(bestFrom);
        TrajectorySample lastSample = ordered.get(bestTo);
        List<TrajectorySample> segment = ordered.subList(bestFrom, bestTo + 1);

        return Optional.of(TrajectoryWarningCandidate
                .builder(TrajectoryRuleConfig.RULE_DWELL, "COURIER", subjectId)
                .level(bestSeconds >= config.getDwellSeconds() * 2d ? "HIGH" : "MEDIUM")
                .occurredAt(lastSample.at())
                .window(first.at(), lastSample.at())
                .geofence(fence)
                .dwell(new TrajectoryWarningCandidate.Dwell(round(bestRadius), round(bestSeconds),
                        config.getDwellSeconds()))
                .evidence(toPoints(segment))
                .source("trident", "dwell points=" + segment.size() + " radius=" + round(bestRadius))
                .dedupKey(TrajectoryRuleConfig.RULE_DWELL + "|" + subjectId + "|" + KEY_TIME.format(lastSample.at()))
                .build());
    }

    /** [from, to] 闭区间内所有点的最小包围半径（米）：取到质心最远的那个距离。 */
    private static double enclosingRadius(List<TrajectorySample> ordered, int from, int to) {
        double sumLng = 0d;
        double sumLat = 0d;
        int n = to - from + 1;
        for (int i = from; i <= to; i++) {
            sumLng += ordered.get(i).lng();
            sumLat += ordered.get(i).lat();
        }
        double cLng = sumLng / n;
        double cLat = sumLat / n;
        double max = 0d;
        for (int i = from; i <= to; i++) {
            max = Math.max(max, haversineM(cLng, cLat, ordered.get(i).lng(), ordered.get(i).lat()));
        }
        return max;
    }

    private List<TrajectoryWarningCandidate.Point> toPoints(List<TrajectorySample> samples) {
        List<TrajectoryWarningCandidate.Point> out = new ArrayList<>(samples.size());
        for (TrajectorySample s : samples) {
            out.add(new TrajectoryWarningCandidate.Point(s.lng(), s.lat(), s.at(), s.speedMps()));
        }
        return out;
    }

    /**
     * 球面距离（米）。与标注自检脚本用同一公式与同一地球半径：
     * 两边算出的距离必须逐米一致，否则阈值复算会对不上。
     */
    public static double haversineM(double lng1, double lat1, double lng2, double lat2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double h = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLng / 2), 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1d, Math.sqrt(h)));
    }

    private static double round(double v) {
        return Math.round(v * 1000d) / 1000d;
    }

    /** 供展示用的时间串（东八区），日志与告警对齐。 */
    public static String format(Instant instant) {
        return ISO.format(instant);
    }
}
