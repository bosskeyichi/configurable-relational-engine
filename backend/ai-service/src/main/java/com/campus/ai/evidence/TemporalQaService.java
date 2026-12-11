package com.campus.ai.evidence;

import com.campus.ai.llm.ModelRouter;
import com.campus.ai.llm.PromptBuilder;
import com.campus.ai.nlp.NaturalTimeParser;
import com.campus.ai.nlp.TimeParseResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 端到端时序问答：带时间的自然语言问题 → 时间窗 → 证据包 → 带证据链的答案（§104 E2-4，MEMORY §115 遗留项）。
 *
 * <h3>这一层只做编排，不新增任何判定口径</h3>
 * 时间表达怎么解析是 {@link NaturalTimeParser} 的事，窗口怎么收敛在 {@link TemporalQueryPlanner}，
 * 证据怎么排序编号在 {@link EvidenceTimeline}，候选怎么回溯在 {@link EvidenceRecallService}。
 * 本类再判一次"要不要澄清"就等于给同一件事留了第二个实现：两处哪天不一致，
 * 用户看到的是一个没有任何线索的空结果。
 *
 * <h3>四态必须分开，不能合并成"没答案"</h3>
 * <ul>
 *   <li>{@link Mode#CLARIFIED}：时间或主体没解析出来。此时<b>不查图</b>，把澄清问题交回用户；</li>
 *   <li>{@link Mode#DEGRADED}：图服务或模型不可用。证据可以为空，但原因必须回传；</li>
 *   <li>{@link Mode#EMPTY}：窗口算出来了，窗口内确实没有可引用的变化。这不是故障；</li>
 *   <li>{@link Mode#ANSWERED}：有证据，答案是组织过的自然语言。</li>
 * </ul>
 * 把 EMPTY 说成 DEGRADED 会让人去重启服务，把 DEGRADED 说成 EMPTY 会把故障当成事实。
 *
 * <h3>证据链先于答案成立</h3>
 * 模型不可用时仍返回完整证据链（{@code answer=null}，{@code answerSource=UNAVAILABLE}）。
 * 这一跳的价值一半在答案上、一半在"每条证据都能回到具体事件或快照"。让后者跟着前者的故障一起消失，
 * 等于把可核对性绑在了模型可用性上。
 */
public class TemporalQaService {

    private static final Logger log = LoggerFactory.getLogger(TemporalQaService.class);

    /** 澄清提示：覆盖范围照实写，不承诺解析器没有的句式。 */
    static final String CLARIFY_HINT =
            "请写清两件事：「查谁」与「查哪段时间」。能识别的时间写法："
            + "2026-11-20、11月20日、昨天、前天、今天、明天、上周三、这周三、上周、这周、"
            + "上个月、本月、最近7天、最近三小时、最近半小时、昨天下午三点；"
            + "「那天」「上次」这类指代会被要求澄清，不会替你猜一个区间。";

    private final TemporalQueryPlanner planner;
    private final NaturalTimeParser timeParser;
    private final EvidenceRecallService recall;
    private final RetrievalPolicy recallPolicy;
    private final ModelRouter modelRouter;
    private final PromptBuilder promptBuilder;
    private final ZoneId zone;

    /**
     * @param modelRouter   可为 {@code null}：不接模型时只返回证据链，答案标记为不可用
     * @param promptBuilder 可为 {@code null}：与 modelRouter 同时为空即"纯证据模式"
     */
    public TemporalQaService(TemporalQueryPlanner planner, NaturalTimeParser timeParser,
                             EvidenceRecallService recall, RetrievalPolicy recallPolicy,
                             ModelRouter modelRouter, PromptBuilder promptBuilder, ZoneId zone) {
        this.planner = planner;
        this.timeParser = timeParser;
        this.recall = recall;
        this.recallPolicy = recallPolicy == null ? RetrievalPolicy.structuredOnly() : recallPolicy;
        this.modelRouter = modelRouter;
        this.promptBuilder = promptBuilder;
        this.zone = zone == null ? ZoneId.of("Asia/Shanghai") : zone;
    }

    /** 回答形态。四种之外没有第五种，调用方按它分支即可。 */
    public enum Mode {
        CLARIFIED,
        DEGRADED,
        EMPTY,
        ANSWERED
    }

    /** 答案来源。模型不可用时为 {@code UNAVAILABLE}，此时 answer 为 null 而证据链仍在。 */
    public enum AnswerSource {
        LLM,
        /** 模型给了结论却没引用任何证据：答案留着，但必须由调用方提示"未经证据校验"。 */
        LLM_UNVERIFIED,
        /** 没有证据就没有答案可组织，这里给的是系统陈述，不是模型推断。 */
        EVIDENCE_EMPTY,
        UNAVAILABLE
    }

    /**
     * 一次提问。
     *
     * @param question   带时间的自然语言问题
     * @param centerType 主体类型（如 {@code Student}）
     * @param centerId   主体 id
     * @param now        当前时刻；显式传入，解析器不读系统时钟
     */
    public record Ask(String question, String centerType, String centerId, Instant now) {
    }

    /**
     * 一次回答。
     *
     * @param parsed      时间解析的原始结果，便于用户核对"系统认成了哪一段"
     * @param citations   证据链逐条明细，顺序与答案里的 [En] 一致
     * @param dropped     被丢弃的向量候选与原因（没走向量时为空）
     * @param warnings    可恢复的问题（模型引用失效、候选未回溯到证据等），不为空时调用方要展示
     * @param elapsedMs   本次回答耗时
     */
    public record Answer(Mode mode, String question, String centerType, String centerId,
                         TimeParseResult parsed, Instant from, Instant to,
                         String answer, AnswerSource answerSource, String modelUsed,
                         List<EvidenceUnit> evidences, List<Map<String, Object>> citations,
                         List<EvidenceRecallService.Dropped> dropped, List<String> warnings,
                         String degradedReason, String clarification, long elapsedMs) {

        public boolean needsClarification() {
            return mode == Mode.CLARIFIED;
        }

        /** 降级或答案未经证据校验时为 true：调用方必须显示，不能当普通答案用。 */
        public boolean degraded() {
            return mode == Mode.DEGRADED || answerSource == AnswerSource.LLM_UNVERIFIED;
        }

        /** 一条证据都没有。EMPTY 与 DEGRADED 都会是 true，由 {@link #debugView()} 的 mode 区分。 */
        public boolean unsupported() {
            return evidences.isEmpty();
        }

        /** 供控制器/脚本直接序列化的视图；字段名与前端已有证据渲染对齐。 */
        public Map<String, Object> toView() {
            Map<String, Object> out = debugView();
            out.put("answer", answer);
            out.put("answerSource", answerSource == null ? null : answerSource.name());
            out.put("citations", citations);
            out.put("dropped", dropped.stream()
                    .map(d -> Map.of("refId", d.refId(), "score", d.score(), "reason", d.reason()))
                    .toList());
            out.put("warnings", warnings);
            return out;
        }

        /** 只含链路诊断字段，不含答案正文。集成测试与日志用这个，避免把答案打散在断言里。 */
        public Map<String, Object> debugView() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("mode", mode.name());
            out.put("question", question);
            out.put("centerType", centerType);
            out.put("centerId", centerId);
            out.put("timeStatus", parsed == null || parsed.status() == null ? null : parsed.status().name());
            out.put("timeRuleCode", parsed == null ? null : parsed.ruleCode());
            out.put("timeMatchedText", parsed == null ? null : parsed.matchedText());
            out.put("from", from == null ? null : from.toString());
            out.put("to", to == null ? null : to.toString());
            out.put("degradedReason", degradedReason);
            out.put("clarification", clarification);
            out.put("evidenceCount", evidences.size());
            out.put("elapsedMs", elapsedMs);
            return out;
        }
    }

    /** 不带语义召回的问答：只用时间窗内的快照差集与事件。 */
    public Answer ask(Ask ask) {
        return ask(ask, null, null);
    }

    /**
     * 带语义召回的问答。
     *
     * @param semanticQuery 查询向量；{@code null} 或空表示本场景不走向量
     * @param lookup        候选 refId → 证据单元；回溯不到即丢弃，不用候选元数据补一条假证据
     */
    public Answer ask(Ask ask, double[] semanticQuery, Function<String, EvidenceUnit> lookup) {
        long startedAt = System.nanoTime();
        if (ask == null || ask.question() == null || ask.question().isBlank()) {
            return clarified(ask, null, "请描述要查的问题，并写明主体与时间范围。", startedAt);
        }
        if (isBlank(ask.centerType()) || isBlank(ask.centerId())) {
            return clarified(ask, null, "请说明查的是哪个对象：缺主体类型或主体 id 时无法取证据。", startedAt);
        }

        TimeParseResult parsed = timeParser.parse(ask.question(), ask.now(), zone);
        TemporalQueryPlanner.Plan plan = planner.planByParsed(parsed, ask.centerType(), ask.centerId());
        if (plan.needsClarification()) {
            return clarified(ask, parsed, plan.clarification(), startedAt);
        }

        List<String> warnings = new ArrayList<>();
        List<EvidenceRecallService.Dropped> dropped = new ArrayList<>();
        List<EvidenceUnit> evidences = new ArrayList<>(plan.evidences());
        if (semanticQuery != null && semanticQuery.length > 0 && recall != null) {
            evidences.addAll(mergeRecalled(plan, semanticQuery, lookup, dropped, warnings));
        }
        evidences = EvidenceTimeline.renumber(evidences);
        List<Map<String, Object>> citations = citations(evidences);

        if (plan.degraded()) {
            return new Answer(Mode.DEGRADED, ask.question(), ask.centerType(), ask.centerId(),
                    parsed, plan.from(), plan.to(), null, AnswerSource.UNAVAILABLE, null,
                    evidences, citations, dropped, warnings, plan.degradedReason(), null, elapsed(startedAt));
        }

        if (evidences.isEmpty()) {
            String statement = "窗口 " + plan.from() + " 至 " + plan.to()
                    + " 内没有可引用的变化（快照差集为空，事件记录为空）。这是窗口内的事实，不是服务故障。";
            return new Answer(Mode.EMPTY, ask.question(), ask.centerType(), ask.centerId(),
                    parsed, plan.from(), plan.to(), statement, AnswerSource.EVIDENCE_EMPTY, null,
                    evidences, citations, dropped, warnings, null, null, elapsed(startedAt));
        }

        if (modelRouter == null) {
            return new Answer(Mode.DEGRADED, ask.question(), ask.centerType(), ask.centerId(),
                    parsed, plan.from(), plan.to(), null, AnswerSource.UNAVAILABLE, null,
                    evidences, citations, dropped, warnings, "未接入模型：证据链已返回，答案未生成", null,
                    elapsed(startedAt));
        }

        String systemPrompt = promptBuilder == null ? defaultSystemPrompt() : promptBuilder.temporalQaSystemPrompt();
        String userMessage = evidenceBlock(plan.from(), plan.to()) + renderEvidence(evidences);
        String answerText;
        String modelUsed;
        try {
            ModelRouter.LlmResult r = modelRouter.chat(systemPrompt, userMessage);
            answerText = r.getContent();
            modelUsed = r.getModel();
        } catch (ModelRouter.LlmException e) {
            // 模型不可用不改证据：证据来自图服务，与模型是两条独立链路。
            log.warn("时序问答模型不可用，仅返回证据链: {}", e.getMessage());
            return new Answer(Mode.DEGRADED, ask.question(), ask.centerType(), ask.centerId(),
                    parsed, plan.from(), plan.to(), null, AnswerSource.UNAVAILABLE, e.getModel(),
                    evidences, citations, dropped, warnings,
                    "模型不可用：" + e.getMessage() + "；证据链已返回，可直接核对", null, elapsed(startedAt));
        }

        List<String> missing = EvidenceTimeline.unmatchedRefs(answerText, evidences);
        if (!missing.isEmpty()) {
            warnings.add("答案引用了证据包里不存在的编号：" + missing + "，这些引用不可核对");
        }
        AnswerSource source;
        if (EvidenceTimeline.unsupported(answerText, evidences)) {
            source = AnswerSource.LLM_UNVERIFIED;
            warnings.add("答案没有引用任何一条证据，结论无法回溯到窗口内的事实");
        } else {
            source = AnswerSource.LLM;
        }
        return new Answer(Mode.ANSWERED, ask.question(), ask.centerType(), ask.centerId(),
                parsed, plan.from(), plan.to(), answerText, source, modelUsed,
                evidences, citations, dropped, warnings, null, null, elapsed(startedAt));
    }

    /**
     * 合并语义召回的证据。
     *
     * <p>候选必须同时过两关才算证据：能回溯到 {@link EvidenceUnit}，且该证据落在本次时间窗内。
     * 只过第一关的话，"语义相近但发生在上个月"的记录会混进证据包——
     * 它既没证明本窗口的事实，又占掉一条引用位。
     */
    private List<EvidenceUnit> mergeRecalled(TemporalQueryPlanner.Plan plan, double[] semanticQuery,
                                             Function<String, EvidenceUnit> lookup,
                                             List<EvidenceRecallService.Dropped> dropped,
                                             List<String> warnings) {
        EvidenceRecallService.RecallOutcome outcome = recall.recall(semanticQuery, recallPolicy, lookup);
        dropped.addAll(outcome.dropped());
        if (outcome.unsupported() && outcome.candidateCount() > 0) {
            warnings.add("向量召回 " + outcome.candidateCount() + " 个候选，没有一条回溯到证据");
        }
        List<EvidenceUnit> kept = new ArrayList<>();
        for (EvidenceUnit u : outcome.evidences()) {
            if (u.at() == null) {
                dropped.add(new EvidenceRecallService.Dropped(u.refId(), 0d, "证据缺时刻，无法在窗口内核对"));
                continue;
            }
            if (u.at().isBefore(plan.from()) || u.at().isAfter(plan.to())) {
                dropped.add(new EvidenceRecallService.Dropped(u.refId(), 0d,
                        "证据时刻 " + u.at() + " 落在窗口 " + plan.from() + "~" + plan.to() + " 之外"));
                continue;
            }
            kept.add(u);
        }
        return kept;
    }

    /**
     * 证据链明细。
     *
     * <p>时刻、来源、原文句柄三样缺一不可：只给来源分不清哪一刻，
     * 只给时刻追不回是哪条记录，没有句柄点不开原文也就无从核对。
     */
    public static List<Map<String, Object>> citations(List<EvidenceUnit> units) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (EvidenceUnit u : units == null ? List.<EvidenceUnit>of() : units) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("refId", u.refId());
            row.put("kind", u.kind() == null ? null : u.kind().name());
            row.put("at", u.at() == null ? null : u.at().toString());
            row.put("source", u.source());
            row.put("summary", u.summary());
            row.put("subjectType", u.subject() == null ? null : u.subject().type());
            row.put("subjectId", u.subject() == null ? null : u.subject().id());
            row.put("payloadRef", u.payloadRef());
            row.put("truncated", u.truncated());
            out.add(row);
        }
        return out;
    }

    /** 给模型看的证据清单：编号 + 时刻 + 来源 + 主体 + 摘要，一行一条。 */
    static String renderEvidence(List<EvidenceUnit> units) {
        StringBuilder sb = new StringBuilder();
        for (EvidenceUnit u : units) {
            sb.append('[').append(u.refId()).append("] ")
                    .append(u.at() == null ? "时刻缺失" : u.at()).append(" | ")
                    .append(u.source()).append(" | ")
                    .append(u.subject() == null ? "主体缺失" : u.subject().type() + "/" + u.subject().id())
                    .append(" | ").append(u.summary()).append('\n');
        }
        return sb.toString();
    }

    static String evidenceBlock(Instant from, Instant to) {
        return "时间窗：" + from + " 至 " + to + "（闭区间）\n"
                + "证据清单（本窗口内的全部可引用事实，编号由系统给出）：\n";
    }

    /** 默认 system prompt：只准引用给定证据，缺证据要直说。 */
    static String defaultSystemPrompt() {
        return """
                你是时序问答助手。用户会给出一个时间窗与若干条带编号的证据。
                强制规则：
                1. 只能使用证据清单里的事实作答，禁止补充清单之外的数字、事件或推测；
                2. 每个结论后面必须标注所依据的证据编号，格式为 [E1]、[E2]，可以一条结论引用多条；
                3. 证据不足以支撑结论时，直接回答"这段时间的证据不足以回答该问题"，不要给近似结论；
                4. 用中文回答，控制在 200 字以内，不要重复罗列证据原文。
                """;
    }

    static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }

    private static long elapsed(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    private static Answer clarified(Ask ask, TimeParseResult parsed, String question, long startedAt) {
        String q = ask == null ? null : ask.question();
        String cType = ask == null ? null : ask.centerType();
        String cId = ask == null ? null : ask.centerId();
        String clarification = (question == null ? "请补充时间范围。" : question)
                + (question != null && question.contains("能识别的时间写法") ? "" : "\n" + CLARIFY_HINT);
        return new Answer(Mode.CLARIFIED, q, cType, cId, parsed, null, null, null,
                AnswerSource.UNAVAILABLE, null, List.of(), List.of(), List.of(),
                new ArrayList<String>(), null, clarification, elapsed(startedAt));
    }
}
