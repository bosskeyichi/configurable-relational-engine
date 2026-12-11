package com.campus.realtime.core.rule;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 按时间窗重跑轨迹异常判定（K-02 确认）。
 *
 * <h3>为什么需要它</h3>
 * 在线告警是 Flink 窗口的产物，窗口一旦关闭（checkpoint 提交、事件时间水位推过），
 * 那段时间的判定结果就定型了。但有两种情况必须能回算：
 * <ol>
 *   <li><b>回放后重算</b>：失败事件经 {@code /admin/replay} 重投后图会更新，
 *       而检测结果不会自动重算（第六轮设计 §4 边界一）；</li>
 *   <li><b>真实标注重标定</b>：阈值改了以后要拿同一段真实轨迹复算，
 *       才能回答"新阈值在这段数据上会多报还是少报"。</li>
 * </ol>
 *
 * <h3>三条口径，说清楚再写代码</h3>
 * <ol>
 *   <li><b>窗口左闭右开 {@code [from, to)}</b>。相邻两个窗口在边界上不重叠，
 *       同一条轨迹跨窗时不会两边各算一次；这条与图侧 asOf 的历史区间口径一致，
 *       整个项目只用一种区间约定，读代码的人不用每到一处重新确认。</li>
 *   <li><b>先裁点再判定</b>。判定规则只看"给它的点"，把整天的点喂进去，
 *       得到的偏离量与超速段会落到错误的窗口上——时间是告警的归属维度，不是附注。</li>
 *   <li><b>去重键沿用在线告警那一套</b>（{@code ruleCode|subjectId|[fenceCode|]小时桶}），
 *       重跑不发明第二套键格式。两套键意味着同一次异常可能被算成两条，
 *       而"不重复告警"正是本功能存在的另一个理由。</li>
 * </ol>
 *
 * <h3>结果为什么要分三种，而不是"有/无"</h3>
 * {@link Outcome.Status} 区分 {@code NEW}（重算出新异常）、{@code DUPLICATE}（异常存在但已告警过）、
 * {@code NOT_ANOMALY}（这段窗口本来就没有异常）。合并成"没新告警"会让重标定无法判断
 * "阈值调完到底命中了没有"——那正是重跑的主要用途。
 *
 * <p>纯函数，不碰 Spring / Flink / 数据库：重跑的输入是"轨迹点 + 已发告警键"，
 * 落库与推送由调用方决定，这样同一段逻辑能被单测逐窗对账。
 */
public final class TrajectoryWindowRerun {

    /**
     * 小时桶的格式化口径，必须与 {@link TrajectoryAnomalyRule} 内部那份逐字一致。
     *
     * <p>为什么复制一份而不是调用它：{@code TrajectoryAnomalyRule} 当前被另一个并行任务
     * 改着（多边形围栏），此时往里加 public 方法会把未完成的改动卷进本次提交。
     * 复制一份的代价是"两处可能漂移"，对此不靠注释约束、靠用例约束——
     * {@code rerunReusesOnlineDedupKey} 会拿在线判定产出的键与重跑产出的键做等值断言，
     * 任一处改了格式都会立刻变红。
     */
    private static final java.time.format.DateTimeFormatter BUCKET =
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHH")
                    .withZone(java.time.ZoneId.of("Asia/Shanghai"));

    private final TrajectoryAnomalyRule rule;
    private final TrajectoryRuleConfig config;

    public TrajectoryWindowRerun(TrajectoryRuleConfig config) {
        this.config = config;
        this.rule = new TrajectoryAnomalyRule(config);
    }

    /**
     * 重算单个主体在指定窗口内的异常。
     *
     * @param subjectId     主体业务 id（图上的 courierId），告警只带这个，不带身份明文
     * @param samples       该主体的全部轨迹点，可跨窗口；本方法按窗口裁剪
     * @param windowFrom    窗口起点（含）
     * @param windowTo      窗口终点（不含）
     * @param fence         围栏快照，null 表示该窗口不参与偏离判定
     * @param issuedDedupKeys 已发过告警的去重键集合；命中即判 DUPLICATE，不再产出新告警
     */
    public Outcome rerun(String subjectId, List<TrajectorySample> samples,
                         Instant windowFrom, Instant windowTo,
                         TrajectoryWarningCandidate.Geofence fence,
                         Set<String> issuedDedupKeys) {
        if (subjectId == null || subjectId.isBlank()) {
            throw new IllegalArgumentException("subjectId 不能为空");
        }
        if (windowFrom == null || windowTo == null) {
            throw new IllegalArgumentException("重跑窗口的起止时刻都不能为空");
        }
        if (!windowFrom.isBefore(windowTo)) {
            // 空窗或倒置窗不静默返回空：那会让调用方以为"这段没问题"，
            // 实际是参数错了。宁可抛错，让人当场看见。
            throw new IllegalArgumentException("重跑窗口必须 from < to，实际 " + windowFrom + " / " + windowTo);
        }

        List<TrajectorySample> inWindow = slice(samples, windowFrom, windowTo);
        if (inWindow.size() < 2) {
            // 少于两个点无法算隐含速度，也无法构成"连续越界"；这是数据不足，不是异常
            return new Outcome(subjectId, windowFrom, windowTo, Outcome.Status.NOT_ANOMALY,
                    inWindow.size(), null, "窗口内有效点不足 2 个");
        }

        Optional<TrajectoryWarningCandidate> hit = rule.evaluate(subjectId, inWindow, fence);
        if (hit.isEmpty()) {
            return new Outcome(subjectId, windowFrom, windowTo, Outcome.Status.NOT_ANOMALY,
                    inWindow.size(), null, "窗口内未命中任何异常口径");
        }

        TrajectoryWarningCandidate candidate = hit.get();
        boolean issued = issuedDedupKeys != null && issuedDedupKeys.contains(candidate.getDedupKey());
        return new Outcome(subjectId, windowFrom, windowTo,
                issued ? Outcome.Status.DUPLICATE : Outcome.Status.NEW,
                inWindow.size(), candidate,
                issued ? "该异常已告警过（去重键命中），重跑不重复产出" : "重算得到新异常");
    }

    /**
     * 批量重跑：多个主体 × 同一窗口，聚合成一份可读报告。
     *
     * <p>聚合成报告而不是让调用方自己数：重标定要看的是"这段窗口里 NEW/DUPLICATE/NOT_ANOMALY
     * 各多少"，逐条结果没法直接回答。同时保留明细，便于逐条核对哪条被判了什么。
     */
    public Report rerunAll(List<String> subjectIds, Map<String, List<TrajectorySample>> samplesBySubject,
                           Instant windowFrom, Instant windowTo,
                           Map<String, TrajectoryWarningCandidate.Geofence> fenceBySubject,
                           Set<String> issuedDedupKeys) {
        List<Outcome> outcomes = new ArrayList<>();
        for (String subjectId : subjectIds) {
            TrajectoryWarningCandidate.Geofence fence =
                    fenceBySubject == null ? null : fenceBySubject.get(subjectId);
            outcomes.add(rerun(subjectId, samplesBySubject.get(subjectId),
                    windowFrom, windowTo, fence, issuedDedupKeys));
        }
        return new Report(windowFrom, windowTo, outcomes);
    }

    /**
     * 裁剪窗口内的点，并保持时间升序。
     *
     * <p>排序在这里做而不是依赖调用方：位置源给的批次顺序不保证单调，
     * 乱序输入会让隐含速度出现负值或虚高，判定结果整个失真且不报错。
     */
    static List<TrajectorySample> slice(List<TrajectorySample> samples, Instant from, Instant to) {
        List<TrajectorySample> out = new ArrayList<>();
        if (samples == null) {
            return out;
        }
        for (TrajectorySample s : samples) {
            if (s == null || s.at() == null) {
                continue;
            }
            // 左闭右开：== from 算本窗，== to 算下一窗
            if (!s.at().isBefore(from) && s.at().isBefore(to)) {
                out.add(s);
            }
        }
        out.sort((a, b) -> a.at().compareTo(b.at()));
        return out;
    }

    public TrajectoryRuleConfig getConfig() {
        return config;
    }

    /**
     * 小时桶键（东八区 {@code yyyyMMddHH}）。
     *
     * <p>供调用方核对"重跑产出的桶与在线告警的桶是否同一个"，也是本类桶口径的唯一入口。
     * 用 UTC 格式化会得到一个只差时区的键，去重静默失效——这类错不会抛异常，只能靠断言挡。
     */
    public static String hourBucket(Instant at) {
        return BUCKET.format(at);
    }

    /** 单主体单窗口的重跑结果。 */
    public static final class Outcome {

        /** 三态：重算出新异常 / 异常已告警过 / 本窗口无异常。 */
        public enum Status { NEW, DUPLICATE, NOT_ANOMALY }

        private final String subjectId;
        private final Instant windowFrom;
        private final Instant windowTo;
        private final Status status;
        private final int sampleCount;
        private final TrajectoryWarningCandidate candidate;
        private final String reason;

        Outcome(String subjectId, Instant windowFrom, Instant windowTo, Status status,
                int sampleCount, TrajectoryWarningCandidate candidate, String reason) {
            this.subjectId = subjectId;
            this.windowFrom = windowFrom;
            this.windowTo = windowTo;
            this.status = status;
            this.sampleCount = sampleCount;
            this.candidate = candidate;
            this.reason = reason;
        }

        public String getSubjectId() {
            return subjectId;
        }

        public Instant getWindowFrom() {
            return windowFrom;
        }

        public Instant getWindowTo() {
            return windowTo;
        }

        public Status getStatus() {
            return status;
        }

        public int getSampleCount() {
            return sampleCount;
        }

        /** 仅 {@code NEW} / {@code DUPLICATE} 非空；{@code NOT_ANOMALY} 为 null。 */
        public TrajectoryWarningCandidate getCandidate() {
            return candidate;
        }

        public String getReason() {
            return reason;
        }

        public boolean isNew() {
            return status == Status.NEW;
        }

        public boolean isDuplicate() {
            return status == Status.DUPLICATE;
        }
    }

    /** 一次批量重跑的报告：明细 + 计数。 */
    public static final class Report {

        private final Instant windowFrom;
        private final Instant windowTo;
        private final List<Outcome> outcomes;

        Report(Instant windowFrom, Instant windowTo, List<Outcome> outcomes) {
            this.windowFrom = windowFrom;
            this.windowTo = windowTo;
            this.outcomes = List.copyOf(outcomes);
        }

        public Instant getWindowFrom() {
            return windowFrom;
        }

        public Instant getWindowTo() {
            return windowTo;
        }

        public List<Outcome> getOutcomes() {
            return outcomes;
        }

        /** 按三态计数，供管理端直接展示。 */
        public Map<String, Integer> counts() {
            Map<String, Integer> c = new LinkedHashMap<>();
            c.put(Outcome.Status.NEW.name(), 0);
            c.put(Outcome.Status.DUPLICATE.name(), 0);
            c.put(Outcome.Status.NOT_ANOMALY.name(), 0);
            for (Outcome o : outcomes) {
                c.merge(o.getStatus().name(), 1, Integer::sum);
            }
            return c;
        }

        /** 需要落库/推送的新告警（DUPLICATE 与 NOT_ANOMALY 都不进这里）。 */
        public List<Outcome> newOutcomes() {
            List<Outcome> out = new ArrayList<>();
            for (Outcome o : outcomes) {
                if (o.isNew()) {
                    out.add(o);
                }
            }
            return out;
        }

        /** 本次重跑涉及的所有去重键，供调用方并入"已发键"集合，让下一次重跑仍然幂等。 */
        public Set<String> producedDedupKeys() {
            Set<String> keys = new LinkedHashSet<>();
            for (Outcome o : outcomes) {
                if (o.getCandidate() != null) {
                    keys.add(o.getCandidate().getDedupKey());
                }
            }
            return keys;
        }
    }
}
