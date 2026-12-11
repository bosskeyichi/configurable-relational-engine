package com.campus.ai.evidence;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 时间窗证据编排：asOf 快照差集 + 事件回放 → 证据单元（§104 E2-4，docs/第八轮 §3.2）。
 *
 * <h3>为什么必须差集与事件两路合起来</h3>
 * asOf 差集回答"变了什么"，事件回放回答"为什么变"。只有前者是现象——知道 TAKES 边多了一条，
 * 但说不出是谁在哪一刻加的；只有后者是日志——知道 TASK_ACCEPTED 发生了，但说不出图上因此多了什么。
 * 两条拼在一起才构成可核对的因果链，缺任何一半都只能给出一句看起来合理、无法验证的话。
 *
 * <h3>为什么时间判断不在本类做</h3>
 * 第三轮已经定了边的时间窗规则（validFrom &lt;= asOf 且 validTo 为空或 validTo &gt; asOf）。
 * 这里另立一套的话，同一时刻在"图查询"和"证据链"里会得出不同的边集合，而两边都对——那种分歧最难查。
 * 所以本类只做编排：调用方按既有口径算好差集与窗口内事件再传进来。
 *
 * <h3>为什么排序是硬的</h3>
 * 同一问题问两次，证据顺序必须一致，否则模型每次引用 [E1] 指向的东西都不一样，"可核对"就成了空话。
 * 排序键：时刻升序，同刻按来源句柄字典序——后者只给同刻事件一个稳定次序，不代表业务优先级。
 */
public final class EvidenceTimeline {

    /** 单条证据 payload 上限（docs/第八轮 §3.1：单条 4KB）。超限只标 truncated，不悄悄截断。 */
    public static final int MAX_PAYLOAD_BYTES = 4096;
    /** 证据包上限 64KB。 */
    public static final int MAX_BUNDLE_BYTES = 65536;

    /** 答案里的引用写法 [E12]。 */
    private static final Pattern REF = Pattern.compile("\\[E(\\d+)\\]");

    private EvidenceTimeline() {
    }

    /** 快照差集的一段：某主体在两时刻之间的增删。 */
    public record Delta(String subjectType, String subjectId, String edgeType,
                        List<String> added, List<String> removed) {
        public Delta {
            added = added == null ? List.of() : List.copyOf(added);
            removed = removed == null ? List.of() : List.copyOf(removed);
        }

        public boolean empty() {
            return added.isEmpty() && removed.isEmpty();
        }
    }

    /** 回放事件的最小字段集；不依赖 graph-service 的 EventLogRow，避免跨服务编译耦合。 */
    public record EventFact(String eventKey, String eventType, Instant occurredAt, String subjectType,
                            String subjectId, Map<String, Object> detail) {
        public EventFact {
            if (eventKey == null || eventKey.isBlank()) {
                throw new IllegalArgumentException("eventKey 不能为空：证据要能回到具体那一条事件");
            }
            if (eventType == null || eventType.isBlank()) {
                throw new IllegalArgumentException("eventType 不能为空：没有类型的事件说出来没有信息量");
            }
        }
    }

    /**
     * 编排证据包。
     *
     * @param from   窗口起点（含）
     * @param to     窗口终点（含）
     * @param deltas 两个时刻的快照差集
     * @param events 窗口内的回放事件
     */
    public static List<EvidenceUnit> build(Instant from, Instant to, List<Delta> deltas, List<EventFact> events) {
        if (from == null || to == null) {
            throw new IllegalArgumentException("时间窗两端都必须给：缺一端等于问了一个没有边界的区间");
        }
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("窗口终点早于起点: " + to + " < " + from);
        }
        EvidenceUnit.Window window = new EvidenceUnit.Window(from, to);
        List<EvidenceUnit> out = new ArrayList<>();
        // 构建期给临时编号：EvidenceUnit 拒绝空 refId（"系统编号是引用可核对的前提"），
        // 而正式编号要等排序后才能定，所以这里先占位、最后一次 renumber 覆盖。
        int[] tmp = {0};

        for (Delta d : deltas == null ? List.<Delta>of() : deltas) {
            if (d.empty()) {
                // 差集为空不产证据：把"什么都没变"当成一条证据，会让证据数看着很多、信息量是零。
                continue;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("added", d.added());
            payload.put("removed", d.removed());
            payload.put("edgeType", d.edgeType());
            boolean truncated = sizeOf(payload) > MAX_PAYLOAD_BYTES;
            String subject = d.subjectType() + "/" + d.subjectId();
            out.add(new EvidenceUnit("T" + (++tmp[0]), EvidenceUnit.Kind.SNAPSHOT, to, window,
                    new EvidenceUnit.Subject(d.subjectType(), d.subjectId()),
                    summarize(d),
                    "asOf@" + to + " vs " + from,
                    "validFrom",
                    "snapshot://" + subject + "?from=" + from + "&to=" + to,
                    true, truncated, payload));
        }

        for (EventFact e : events == null ? List.<EventFact>of() : events) {
            Map<String, Object> payload = e.detail() == null ? Map.of() : new LinkedHashMap<>(e.detail());
            out.add(new EvidenceUnit("T" + (++tmp[0]), EvidenceUnit.Kind.EVENT, e.occurredAt(), window,
                    new EvidenceUnit.Subject(e.subjectType(), e.subjectId()),
                    e.eventType() + " 发生于 " + e.occurredAt(),
                    "event_log@" + e.eventKey(),
                    "occurredAt",
                    "event://" + e.eventKey(),
                    true, sizeOf(payload) > MAX_PAYLOAD_BYTES, payload));
        }

        // refId 此刻还是 null，排序先用 payloadRef 做稳定序，最后统一编号。
        out.sort(Comparator.comparing(EvidenceUnit::at)
                .thenComparing(u -> u.payloadRef() == null ? "" : u.payloadRef()));
        return renumber(out);
    }

    /**
     * 按证据包上限裁剪。
     *
     * <p>超限按<b>时间等距抽样</b>而不是截尾：截尾会让"最近的变化"整段消失，
     * 而最近的变化恰恰是用户问"为什么变成现在这样"时最需要的部分。等距抽样至少保住时间轴形状。
     */
    public static List<EvidenceUnit> fitBundle(List<EvidenceUnit> units) {
        if (units == null || units.isEmpty()) {
            return List.of();
        }
        if (totalBytes(units) <= MAX_BUNDLE_BYTES) {
            return renumber(units);
        }
        for (int keep = units.size() / 2; keep >= 1; keep = keep / 2) {
            List<EvidenceUnit> sampled = sampleEvenly(units, keep);
            if (totalBytes(sampled) <= MAX_BUNDLE_BYTES) {
                return renumber(sampled);
            }
        }
        // 只留一条时留最后一条：窗口里最后一次变化最能解释"现在为什么是这样"。
        return renumber(sampleEvenly(units, 1));
    }

    /** 时间等距抽样：首尾必留，中间均匀取点。 */
    private static List<EvidenceUnit> sampleEvenly(List<EvidenceUnit> units, int keep) {
        if (keep >= units.size()) {
            return units;
        }
        if (keep == 1) {
            return List.of(units.get(units.size() - 1));
        }
        List<EvidenceUnit> out = new ArrayList<>(keep);
        double step = (units.size() - 1d) / (keep - 1d);
        for (int i = 0; i < keep; i++) {
            out.add(units.get((int) Math.round(i * step)));
        }
        return out;
    }

    /** 统一编号 E1..En。编号由系统给，不由模型给（docs/第八轮 §3.1 第一条）。 */
    public static List<EvidenceUnit> renumber(List<EvidenceUnit> units) {
        List<EvidenceUnit> out = new ArrayList<>(units.size());
        for (int i = 0; i < units.size(); i++) {
            EvidenceUnit u = units.get(i);
            out.add(new EvidenceUnit("E" + (i + 1), u.kind(), u.at(), u.window(), u.subject(), u.summary(),
                    u.source(), u.timeField(), u.payloadRef(), u.openable(), u.truncated(), u.payload()));
        }
        return out;
    }

    /**
     * 引用校验：答案里出现的 [En] 是否都在证据包里。返回未命中的编号。
     *
     * <p>答案一条证据都不引用时，调用方据此标 unsupported=true（docs/第八轮 §3.3）。
     * 这条挡的是模型凭常识编造：没引用却给出结论，只能解释为它不是在回答证据里的东西。
     */
    public static List<String> unmatchedRefs(String answer, List<EvidenceUnit> units) {
        if (answer == null || answer.isBlank()) {
            return List.of();
        }
        Map<String, Boolean> known = new LinkedHashMap<>();
        for (EvidenceUnit u : units == null ? List.<EvidenceUnit>of() : units) {
            known.put(u.refId(), Boolean.TRUE);
        }
        List<String> missing = new ArrayList<>();
        Matcher m = REF.matcher(answer);
        while (m.find()) {
            String ref = "E" + m.group(1);
            if (!known.containsKey(ref) && !missing.contains(ref)) {
                missing.add(ref);
            }
        }
        return missing;
    }

    /** 答案是否没引用任何证据。 */
    public static boolean unsupported(String answer, List<EvidenceUnit> units) {
        if (units == null || units.isEmpty()) {
            return true;
        }
        if (answer == null || answer.isBlank()) {
            return true;
        }
        Matcher m = REF.matcher(answer);
        while (m.find()) {
            String ref = "E" + m.group(1);
            for (EvidenceUnit u : units) {
                if (u.refId().equals(ref)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static String summarize(Delta d) {
        StringBuilder sb = new StringBuilder();
        sb.append("窗口内 ").append(d.subjectType()).append("/").append(d.subjectId());
        if (d.edgeType() != null && !d.edgeType().isBlank()) {
            sb.append(" 的 ").append(d.edgeType());
        }
        if (!d.added().isEmpty()) {
            sb.append(" 新增 ").append(d.added().size()).append(" 条");
        }
        if (!d.removed().isEmpty()) {
            if (!d.added().isEmpty()) {
                sb.append("，");
            }
            sb.append("消失 ").append(d.removed().size()).append(" 条");
        }
        return sb.toString();
    }

    private static int sizeOf(Map<String, Object> payload) {
        return String.valueOf(payload).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    private static int totalBytes(List<EvidenceUnit> units) {
        int sum = 0;
        for (EvidenceUnit u : units) {
            sum += sizeOf(u.payload());
        }
        return sum;
    }

    /** 两个时刻之差是否超过回放窗口上限（沿用第五轮 31 天）。 */
    public static boolean exceedsWindow(Instant from, Instant to, int maxDays) {
        return Duration.between(from, to).toDays() > maxDays;
    }
}
