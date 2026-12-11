package com.campus.ai.evidence;

import com.campus.ai.nlp.NaturalTimeParser;
import com.campus.ai.nlp.TimeParseResult;

import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 问句 → 时间窗 → 证据包 的确定性编排（§104 E2-4，docs/第八轮 §2.2）。
 *
 * <h3>为什么不让模型决定查哪个窗口</h3>
 * 本地小模型选错时间窗不会报错，只会给出一个看起来合理的错答案——比空结果难查得多。
 * 编排写在代码里，选错时日志能写明"问句 → 规则码 → 窗口 [a,b]"，可归因；
 * 模型只在最后一跳把证据组织成自然语言。
 *
 * <h3>三种时间状态必须分开处理</h3>
 * RESOLVED 直接查；CLARIFY 把澄清问题交回用户；UNSUPPORTED 才用调用方给的默认窗口。
 * 把 CLARIFY 当 UNSUPPORTED 用默认窗口，"上次那单"会查出一个答非所问却看不出错了的结果。
 */
public class TemporalQueryPlanner {

    /** 单次查询窗口上限，沿用第五轮 31 天（超过它 event_log 全表扫代价不可控）。 */
    public static final int MAX_WINDOW_DAYS = 31;

    private final GraphEvidenceClient client;
    private final NaturalTimeParser timeParser;
    private final ZoneId zone;

    public TemporalQueryPlanner(GraphEvidenceClient client, NaturalTimeParser timeParser, ZoneId zone) {
        this.client = client;
        this.timeParser = timeParser;
        this.zone = zone == null ? ZoneId.of("Asia/Shanghai") : zone;
    }

    /** 一次编排的结果。{@code clarification} 非空表示需要用户澄清，此时证据为空。 */
    public record Plan(Instant from, Instant to, String centerType, String centerId,
                       List<EvidenceUnit> evidences, String clarification, String degradedReason) {

        public boolean needsClarification() {
            return clarification != null;
        }

        /** 有降级（图服务不可用等）时为 true；前端必须显示，不能静默当成"没变化"。 */
        public boolean degraded() {
            return degradedReason != null;
        }
    }

    /**
     * 按问句编排。
     *
     * @param now 当前时刻，显式传入以便测试固定时间（解析器不读系统时钟）
     */
    public Plan planByQuestion(String question, String centerType, String centerId, Instant now) {
        if (question == null || question.isBlank()) {
            return clarification("请说明要查的时间范围。");
        }
        return planByParsed(timeParser.parse(question, now, zone), centerType, centerId);
    }

    /**
     * 用已经解析好的时间结果编排。
     *
     * <p>单独开这个入口，是为了让上层（{@link TemporalQaService}）能只解析一次就把原始
     * {@link TimeParseResult} 留在回答里给用户核对。若上层自己再判一遍三态，
     * "未命中要不要澄清"就有了两处实现——两处哪天不一致，用户看到的是一个莫名其妙的空结果。
     * 判定逻辑只在本方法一处。
     */
    public Plan planByParsed(TimeParseResult parsed, String centerType, String centerId) {
        if (parsed == null || parsed.status() == TimeParseResult.Status.CLARIFY) {
            String reason = parsed == null ? "无法解析时间表达" : parsed.clarifyQuestion();
            return clarification(reason);
        }
        if (parsed.status() == TimeParseResult.Status.UNSUPPORTED) {
            // 完全不含时间表达：不替用户假设窗口，交回澄清。默认窗口会把
            // "这个学生怎么样"和"这个学生上学期怎么样"落进同一区间而看不出差别。
            return clarification("问句里没有时间范围，请补充具体时间，例如「最近一周」「11 月 20 日到 25 日」。");
        }
        return planWindow(centerType, centerId, parsed.from(), parsed.to());
    }

    /** 用给定窗口编排（供已有时间范围的调用方与集成测试）。 */
    public Plan planWindow(String centerType, String centerId, Instant from, Instant to) {
        if (from == null || to == null) {
            return clarification("时间窗两端都必须给：缺一端等于问了一个没有边界的区间。");
        }
        if (to.isBefore(from)) {
            Instant t = from;
            from = to;
            to = t;
        }
        if (EvidenceTimeline.exceedsWindow(from, to, MAX_WINDOW_DAYS)) {
            to = from.plus(MAX_WINDOW_DAYS, ChronoUnit.DAYS);
        }
        try {
            GraphEvidenceClient.Snapshot before = client.snapshotAt(centerType, centerId, from, 1);
            GraphEvidenceClient.Snapshot after = client.snapshotAt(centerType, centerId, to, 1);
            List<EvidenceTimeline.Delta> deltas = client.diff(before, after);
            List<EvidenceTimeline.EventFact> events =
                    client.eventsBetween(from, to, null, List.of(centerType));
            List<EvidenceUnit> evidences = EvidenceTimeline.fitBundle(
                    EvidenceTimeline.build(from, to, deltas, events));
            return new Plan(from, to, centerType, centerId, evidences, null, null);
        } catch (GraphEvidenceClient.TargetNotFoundException e) {
            // 查无此节点：业务答案，不是故障。说清楚"没有这个对象"，
            // 别让用户以为服务挂了去重启——那是把业务结果误报成运维事故。
            return clarification("没有找到 " + centerType + "/" + centerId + " 这个对象，请确认主体是否正确。");
        } catch (GraphEvidenceClient.EvidenceUnavailableException e) {
            // 图服务不可用：空证据 + 降级原因，绝不伪造"窗口内没有变化"。
            return new Plan(from, to, centerType, centerId, List.of(), null, e.getMessage());
        }
    }

    private Plan clarification(String reason) {
        return new Plan(null, null, null, null, List.of(), reason, null);
    }

    /** 证据包的纯文本清单，供前端在答案下方逐条展示。 */
    public static List<String> citationLines(List<EvidenceUnit> units) {
        List<String> out = new ArrayList<>();
        if (units == null) {
            return out;
        }
        for (EvidenceUnit u : units) {
            out.add("[" + u.refId() + "] " + u.summary() + "（" + u.source() + "）");
        }
        return out;
    }
}
