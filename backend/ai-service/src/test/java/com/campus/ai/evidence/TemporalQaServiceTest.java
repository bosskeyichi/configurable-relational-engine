package com.campus.ai.evidence;

import com.campus.ai.config.AiProperties;
import com.campus.ai.llm.ModelRouter;
import com.campus.ai.llm.OllamaClient;
import com.campus.ai.nlp.RuleBasedTimeParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端时序问答（§104 E2-4 收尾用例，MEMORY §115 遗留项）。
 *
 * <p>四类分支必须各自成立，且互相可区分：
 * <ul>
 *   <li><b>时间解析命中</b> → 窗口算出来，证据按编号返回；</li>
 *   <li><b>时间解析未命中</b> → 明确澄清，不查图、不替用户猜区间；</li>
 *   <li><b>无证据</b> → EMPTY，说清"窗口内没有可引用的变化"，不冒充故障；</li>
 *   <li><b>多证据</b> → 顺序稳定、每条带来源与时刻；答案引用不存在的编号或完全不引用时都要报警。</li>
 * </ul>
 *
 * <p>桩用真实 HTTP 而不是 mock：编排最容易错的地方是"两次快照取的 asOf 对不对"，
 * 那只有真实请求能验。
 */
class TemporalQaServiceTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /** 2026-11-25 周三 10:00，固定基准，解析器不读系统时钟。 */
    private static final Instant NOW = LocalDateTime.of(2026, 11, 25, 10, 0).atZone(ZONE).toInstant();

    private HttpServer server;
    private final ObjectMapper mapper = new ObjectMapper();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    // ------------------------------------------------------------------ 桩

    /**
     * 起一个假 graph-service。
     *
     * @param withChanges true 时第二次快照比第一次多一个课程节点与一条 TAKES 边，并回放两条事件
     */
    private TemporalQaService service(boolean withChanges, String llmAnswer, double[] query,
                                      Map<String, EvidenceUnit> evidenceByRef) {
        return service(withChanges, llmAnswer, query, evidenceByRef, false);
    }

    private TemporalQaService service(boolean withChanges, String llmAnswer, double[] query,
                                      Map<String, EvidenceUnit> evidenceByRef, boolean graphDown) {
        AtomicInteger graphCalls = new AtomicInteger();
        AtomicReference<String> llmSeen = new AtomicReference<>("");
        if (!graphDown) {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/api/graph/graph", ex -> {
                    // 用 asOf 判断这份是窗口起点还是终点：按调用次数判会在"同一问题问两次"时
                    // 第二次把起点也当成终点，两次快照相同→差集为空，现象上像证据丢了。
                    graphCalls.incrementAndGet();
                    String q = ex.getRequestURI().getQuery();
                    boolean second = q != null && q.contains("2026-11-25");
                    String body = withChanges && second
                            ? "{\"code\":0,\"data\":{\"nodes\":[{\"id\":\"S:1\",\"label\":\"Student\"},"
                              + "{\"id\":\"C:1002\",\"label\":\"Course\"}],"
                              + "\"edges\":[{\"id\":\"E:2\",\"type\":\"TAKES\"}]}}"
                            : "{\"code\":0,\"data\":{\"nodes\":[{\"id\":\"S:1\",\"label\":\"Student\"}],"
                              + "\"edges\":[]}}";
                    reply(ex, 200, body);
                });
                server.createContext("/api/graph/audit/events", ex -> {
                    String body = withChanges
                            ? "{\"code\":0,\"data\":{\"items\":["
                              + "{\"eventKey\":\"k1\",\"eventType\":\"TAKES_ADDED\","
                              + "\"occurredAt\":\"2026-11-21T02:00:00Z\",\"sceneId\":\"campus\",\"status\":\"APPLIED\"},"
                              + "{\"eventKey\":\"k2\",\"eventType\":\"SCORE_UPDATED\","
                              + "\"occurredAt\":\"2026-11-22T03:00:00Z\",\"sceneId\":\"campus\",\"status\":\"APPLIED\"}"
                              + "]}}"
                            : "{\"code\":0,\"data\":{\"items\":[]}}";
                    reply(ex, 200, body);
                });
                server.start();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        AiProperties props = new AiProperties();
        props.setGraphBaseUrl(graphDown ? "http://127.0.0.1:9" : "http://127.0.0.1:" + server.getAddress().getPort());
        GraphEvidenceClient client = new GraphEvidenceClient(props, mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(300)).build(),
                Duration.ofMillis(graphDown ? 300 : 2000), "ADMIN");

        TemporalQueryPlanner planner = new TemporalQueryPlanner(client, new RuleBasedTimeParser(), ZONE);

        VectorIndex index = new VectorIndex();
        RetrievalPolicy policy = RetrievalPolicy.structuredOnly();
        if (query != null) {
            index.put("EVT:k1", new double[]{1, 0}, Map.of());
            if (evidenceByRef != null) {
                for (String ref : evidenceByRef.keySet()) {
                    index.put(ref, new double[]{0.95, 0.05}, Map.of());
                }
            }
            policy = new RetrievalPolicy(RetrievalPolicy.Strategy.HYBRID, 5, 0.0d);
        }

        return new TemporalQaService(planner, new RuleBasedTimeParser(),
                new EvidenceRecallService(index), policy,
                stubRouter(llmAnswer, llmSeen), null, ZONE);
    }

    /** 固定输出的模型：只测编排，不测 Ollama。 */
    private ModelRouter stubRouter(String answer, AtomicReference<String> seen) {
        AiProperties props = new AiProperties();
        OllamaClient never = new OllamaClient(props, mapper);
        return new ModelRouter(props, never) {
            @Override
            public LlmResult chat(String systemPrompt, String userMessage) {
                seen.set(userMessage);
                if (answer == null) {
                    throw new LlmException("qwen2.5:7b", true, "Ollama 未启动");
                }
                return new LlmResult(answer, "qwen2.5:7b", false);
            }
        };
    }

    private static void reply(HttpExchange ex, int status, String body) throws java.io.IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private static TemporalQaService.Ask ask(String question) {
        return new TemporalQaService.Ask(question, "Student", "1", NOW);
    }

    // ------------------------------------------------------------------ 一、时间解析命中

    @Test
    @DisplayName("命中：相对时间窗解析成功 → 证据包齐全，每条带来源与时刻，答案引用 [E1]")
    void resolvedTimeProducesAnswerWithCitations() {
        TemporalQaService svc = service(true, "该生近期新增一门选课 [E1]，并有选课事件 [E2]。", null, null);

        TemporalQaService.Answer a = svc.ask(ask("这个学生最近7天有什么变化"));

        assertEquals(TemporalQaService.Mode.ANSWERED, a.mode());
        assertEquals(TemporalQaService.AnswerSource.LLM, a.answerSource());
        assertFalse(a.needsClarification());
        assertNotNull(a.from());
        assertEquals(NOW, a.to(), "「最近7天」的终点就是基准时刻");
        assertEquals(NOW.minusSeconds(7 * 24 * 3600L), a.from());
        assertEquals("RESOLVED", a.parsed().status().name());
        assertEquals("REL_RECENT", a.parsed().ruleCode());

        // 差集一条（Course 节点 + TAKES 边分两组，此处按组计两条）+ 事件两条
        assertTrue(a.evidences().size() >= 2, "多证据场景，实际 " + a.evidences().size());
        assertEquals(a.evidences().size(), a.citations().size());
        for (Map<String, Object> c : a.citations()) {
            assertNotNull(c.get("refId"));
            assertNotNull(c.get("at"), "证据必须带时刻，否则无法在窗口内核对");
            assertNotNull(c.get("source"), "证据必须带来源，否则无法回溯");
            assertNotNull(c.get("payloadRef"), "证据必须带原文句柄，否则点不开原文");
        }
        assertTrue(a.warnings().isEmpty(), "正常链路不该有告警：" + a.warnings());
    }

    @Test
    @DisplayName("命中：绝对日期与时段词同样落到确定区间")
    void resolvedAbsoluteDateAndPeriod() {
        TemporalQaService svc = service(true, "见 [E1]。", null, null);

        TemporalQaService.Answer day = svc.ask(ask("2026-11-20 这个学生发生了什么"));
        assertEquals(TemporalQaService.Mode.ANSWERED, day.mode());
        assertEquals(LocalDateTime.of(2026, 11, 20, 0, 0).atZone(ZONE).toInstant(), day.from());
        assertEquals("ABS_DATE", day.parsed().ruleCode());

        TemporalQaService.Answer period = svc.ask(ask("昨天下午三点他做了什么"));
        assertEquals(TemporalQaService.Mode.ANSWERED, period.mode());
        assertEquals(LocalDateTime.of(2026, 11, 24, 15, 0).atZone(ZONE).toInstant(), period.from());
    }

    // ------------------------------------------------------------------ 二、时间解析未命中

    @Test
    @DisplayName("未命中：指代不明 → 明确澄清，不查图、不猜区间")
    void ambiguousTimeAsksForClarification() {
        TemporalQaService svc = service(true, "不该被调到", null, null);

        TemporalQaService.Answer a = svc.ask(ask("那天他接的单后来怎么样了"));

        assertEquals(TemporalQaService.Mode.CLARIFIED, a.mode());
        assertTrue(a.needsClarification());
        assertNull(a.from(), "澄清态不许给出窗口：给了就等于替用户猜了一个区间");
        assertNull(a.to());
        assertTrue(a.evidences().isEmpty());
        assertNotNull(a.clarification());
        assertTrue(a.clarification().contains("哪一段时间"), "澄清文案要指向具体缺口：" + a.clarification());
        assertNotNull(a.parsed());
        assertEquals("CLARIFY", a.parsed().status().name());
    }

    @Test
    @DisplayName("未命中：问句完全没有时间表达 → 澄清并给出可用的写法示例")
    void missingTimeExpressionAsksForClarification() {
        TemporalQaService svc = service(true, "不该被调到", null, null);

        TemporalQaService.Answer a = svc.ask(ask("这个学生表现怎么样"));

        assertEquals(TemporalQaService.Mode.CLARIFIED, a.mode());
        assertNull(a.from());
        assertEquals("UNSUPPORTED", a.parsed().status().name());
        assertTrue(a.clarification().contains("最近7天"), "澄清提示要给出真实支持的写法");
        assertTrue(a.evidences().isEmpty());
    }

    @Test
    @DisplayName("未命中：缺主体同样澄清，不带着空主体去查图")
    void missingSubjectAsksForClarification() {
        TemporalQaService svc = service(true, "不该被调到", null, null);

        TemporalQaService.Answer noType = svc.ask(
                new TemporalQaService.Ask("最近7天有什么变化", null, "1", NOW));
        assertEquals(TemporalQaService.Mode.CLARIFIED, noType.mode());

        TemporalQaService.Answer noId = svc.ask(
                new TemporalQaService.Ask("最近7天有什么变化", "Student", "  ", NOW));
        assertEquals(TemporalQaService.Mode.CLARIFIED, noId.mode());

        TemporalQaService.Answer blank = svc.ask(new TemporalQaService.Ask("  ", "Student", "1", NOW));
        assertEquals(TemporalQaService.Mode.CLARIFIED, blank.mode());
    }

    // ------------------------------------------------------------------ 三、无证据

    @Test
    @DisplayName("无证据：窗口算出来但没有任何变化 → EMPTY，说清是事实不是故障")
    void emptyWindowIsNotDegraded() {
        TemporalQaService svc = service(false, "不该被调到", null, null);

        TemporalQaService.Answer a = svc.ask(ask("这个学生最近7天有什么变化"));

        assertEquals(TemporalQaService.Mode.EMPTY, a.mode());
        assertEquals(TemporalQaService.AnswerSource.EVIDENCE_EMPTY, a.answerSource());
        assertTrue(a.unsupported());
        assertFalse(a.degraded(), "窗口内无变化不是降级，不该显示成服务故障");
        assertNotNull(a.answer());
        assertTrue(a.answer().contains("不是服务故障"));
        assertNotNull(a.from(), "EMPTY 也必须有窗口，否则分不清是没查还是查了没结果");
        assertTrue(a.citations().isEmpty());
    }

    @Test
    @DisplayName("无证据：图服务不可用 → DEGRADED，与 EMPTY 可区分且不伪造「没变化」")
    void graphDownIsDegradedNotEmpty() {
        TemporalQaService svc = service(true, "不该被调到", null, null, true);

        TemporalQaService.Answer a = svc.ask(ask("这个学生最近7天有什么变化"));

        assertEquals(TemporalQaService.Mode.DEGRADED, a.mode());
        assertTrue(a.degraded());
        assertTrue(a.unsupported());
        assertNotNull(a.degradedReason());
        assertNull(a.answer(), "降级时不给答案，避免用户当成结论");
        assertNotNull(a.from());
    }

    @Test
    @DisplayName("模型不可用：证据链照常返回，答案标记不可用")
    void modelDownStillReturnsEvidenceChain() {
        TemporalQaService svc = service(true, null, null, null);

        TemporalQaService.Answer a = svc.ask(ask("这个学生最近7天有什么变化"));

        assertEquals(TemporalQaService.Mode.DEGRADED, a.mode());
        assertEquals(TemporalQaService.AnswerSource.UNAVAILABLE, a.answerSource());
        assertFalse(a.evidences().isEmpty(), "证据来自图服务，与模型是两条链路，模型挂了不该一起消失");
        assertTrue(a.degradedReason().contains("模型不可用"));
        assertNull(a.answer());
    }

    // ------------------------------------------------------------------ 四、多证据与引用校验

    @Test
    @DisplayName("多证据：编号稳定递增，两次提问顺序一致")
    void multipleEvidencesAreStableAndOrdered() {
        TemporalQaService svc = service(true, "依据 [E1] 与 [E2]。", null, null);

        TemporalQaService.Answer first = svc.ask(ask("这个学生最近7天有什么变化"));
        TemporalQaService.Answer second = svc.ask(ask("这个学生最近7天有什么变化"));

        List<String> ids = first.evidences().stream().map(EvidenceUnit::refId).toList();
        java.util.List<String> expected = new java.util.ArrayList<>();
        for (int i = 1; i <= ids.size(); i++) {
            expected.add("E" + i);
        }
        assertEquals(expected, ids, "编号必须是 E1..En 的连续升序");
        java.util.List<String> secondIds = second.evidences().stream().map(EvidenceUnit::refId).toList();
        String diag = " firstMode=" + first.mode() + " secondMode=" + second.mode()
                + " firstFrom=" + first.from() + " firstTo=" + first.to()
                + " secondFrom=" + second.from() + " secondTo=" + second.to()
                + " firstRefs=" + first.citations().stream().map(c -> c.get("payloadRef")).toList()
                + " secondRefs=" + second.citations().stream().map(c -> c.get("payloadRef")).toList();
        assertEquals(ids, secondIds, "同一问题两次提问编号必须一致，否则 [E1] 指向的东西每次都变" + diag);
        for (int i = 1; i < first.evidences().size(); i++) {
            Instant prev = first.evidences().get(i - 1).at();
            Instant cur = first.evidences().get(i).at();
            assertFalse(prev != null && cur != null && cur.isBefore(prev), "证据按时刻升序");
        }
    }

    @Test
    @DisplayName("多证据冲突：答案引用了不存在的编号 → 明确告警，不静默放过")
    void unknownCitationIsReported() {
        TemporalQaService svc = service(true, "该生新增选课 [E1]，另有评分变动 [E9]。", null, null);

        TemporalQaService.Answer a = svc.ask(ask("这个学生最近7天有什么变化"));

        assertEquals(TemporalQaService.Mode.ANSWERED, a.mode());
        assertEquals(TemporalQaService.AnswerSource.LLM, a.answerSource());
        assertTrue(a.warnings().stream().anyMatch(w -> w.contains("E9")),
                "引用了不存在的证据必须点名告警：" + a.warnings());
    }

    @Test
    @DisplayName("多证据冲突：答案一条证据都不引用 → 标 LLM_UNVERIFIED 并算降级")
    void answerWithoutCitationIsUnverified() {
        TemporalQaService svc = service(true, "这名学生最近状态不错。", null, null);

        TemporalQaService.Answer a = svc.ask(ask("这个学生最近7天有什么变化"));

        assertEquals(TemporalQaService.Mode.ANSWERED, a.mode());
        assertEquals(TemporalQaService.AnswerSource.LLM_UNVERIFIED, a.answerSource());
        assertTrue(a.degraded(), "没有出处的结论必须让调用方标出来");
        assertTrue(a.warnings().stream().anyMatch(w -> w.contains("没有引用")));
        assertFalse(a.evidences().isEmpty(), "证据仍然返回，用户自己就能核对");
    }

    // ------------------------------------------------------------------ 向量召回：候选必须回溯

    @Test
    @DisplayName("向量只做候选：回溯不到证据的被丢弃并写明原因，回溯到但落在窗口外的也丢弃")
    void vectorCandidatesMustBacktrackInsideWindow() {
        EvidenceUnit outside = new EvidenceUnit("EVT:old", EvidenceUnit.Kind.EVENT,
                NOW.minusSeconds(60L * 24 * 3600), // 60 天前，超出本次 7 天窗口
                new EvidenceUnit.Window(NOW.minusSeconds(60L * 24 * 3600), NOW),
                new EvidenceUnit.Subject("Student", "1"), "旧事件", "event_log@old", "occurredAt",
                "event://old", true, false, Map.of());
        TemporalQaService svc = service(true, "见 [E1]。", new double[]{1, 0}, Map.of("EVT:old", outside));

        TemporalQaService.Answer a = svc.ask(ask("这个学生最近7天有什么变化"), new double[]{1, 0},
                ref -> "EVT:old".equals(ref) ? outside : null);

        assertEquals(TemporalQaService.Mode.ANSWERED, a.mode());
        assertTrue(a.dropped().stream().anyMatch(d -> d.refId().equals("EVT:k1")),
                "回溯不到证据的候选要被丢弃：" + a.dropped());
        assertTrue(a.dropped().stream().anyMatch(d -> d.refId().equals("EVT:old")
                        && d.reason().contains("窗口")),
                "回溯到但窗口外的证据不该占引用位：" + a.dropped());
        assertFalse(a.evidences().stream().anyMatch(u -> u.payloadRef().equals("event://old")),
                "窗口外证据不许进证据包");
    }

    @Test
    @DisplayName("序列化视图：字段名与前端契约一致，证据链在 toView 里完整")
    void viewExposesChainFields() {
        TemporalQaService svc = service(true, "依据 [E1]。", null, null);

        Map<String, Object> view = svc.ask(ask("这个学生最近7天有什么变化")).toView();

        assertEquals("ANSWERED", view.get("mode"));
        assertEquals("LLM", view.get("answerSource"));
        assertNotNull(view.get("from"));
        assertNotNull(view.get("to"));
        assertTrue(view.containsKey("citations"));
        assertTrue(view.containsKey("warnings"));
        assertEquals(0, view.get("dropped") instanceof List<?> l ? l.size() : -1);
        assertNull(view.get("degradedReason"));
    }
}
