package com.campus.graph.dispatch;

import com.campus.graph.common.BizException;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphEdge;
import com.campus.graph.domain.GraphNode;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.GraphView;
import com.campus.graph.domain.RelationTypeRef;
import com.campus.graph.dto.MatchResponseVO;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.OrderLifecycle;
import com.campus.graph.engine.SceneEffectExecutor;
import com.campus.graph.service.BilateralMatchService;
import com.campus.graph.service.SceneEventIngestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 接单场景端到端测试，对应用例编号 E-01 ~ E-10（docs/第四轮设计与候选落实.md §2.5）。
 *
 * <p>与执行器测试的分工：那边验证单个 effect 翻成图写入，这里验证<b>四段事件串成闭环</b>——
 * 发布、接单、完成、评价各走一遍，每一步都回读图确认状态与关系一致。少一环就等于
 * "单条都写对了，串起来跑不通"，而这类问题恰恰是最难在上线后定位的。
 *
 * <p>数据全部用 service-dispatch 的真实场景配置构造，不 mock 存储：状态机读的是
 * {@code task.status} 属性，关系落在 {@code ACCEPTS} 边上，只有走真实存储才测得到读取口径。
 */
class DispatchEndToEndTest {

    private static final Instant AT = Instant.parse("2026-11-20T00:00:00Z");
    private static final String T0 = "2026-11-20T08:00:00+08:00";
    private static final String T1 = "2026-11-20T09:00:00+08:00";
    private static final String T2 = "2026-11-20T10:00:00+08:00";

    private GraphSceneTypes sceneTypes;
    private InMemoryGraphStore store;
    private SceneEventIngestService ingest;
    private BilateralMatchService matchService;
    private GraphTypeCatalog catalog;
    private GraphTypeRef taskType;
    private GraphTypeRef workerType;
    private GraphTypeRef requesterType;
    private GraphTypeRef skillType;
    private GraphTypeRef areaType;

    @BeforeEach
    void setUp() {
        sceneTypes = new GraphSceneTypes(engineRoot().toString(), "service-dispatch");
        sceneTypes.init();
        catalog = sceneTypes.catalog();
        store = new InMemoryGraphStore();
        store.setCatalog(catalog);
        ingest = new SceneEventIngestService(sceneTypes, store);
        matchService = new BilateralMatchService(store, sceneTypes, new GraphProperties());
        taskType = catalog.byLabel("Task").orElseThrow();
        workerType = catalog.byLabel("Worker").orElseThrow();
        requesterType = catalog.byLabel("Requester").orElseThrow();
        skillType = catalog.byLabel("Skill").orElseThrow();
        areaType = catalog.byLabel("Area").orElseThrow();
        skeleton();
    }

    private static Path engineRoot() {
        for (String candidate : List.of("config/engine", "../config/engine", "../../config/engine")) {
            Path path = Path.of(candidate);
            if (Files.isRegularFile(path.resolve("scene.schema.json"))) {
                return path.toAbsolutePath();
            }
        }
        throw new IllegalStateException("找不到 config/engine，无法加载 service-dispatch 场景");
    }

    // ---------------------------------------------------------------- 造数据

    /** 骨架：一个需求方、两个技能、一个有中心点的区域、一个能接单的接单者。 */
    private void skeleton() {
        store.upsertNode(requesterType, "r-1", Map.of("requesterId", "r-1", "name", "需求方甲"));
        store.upsertNode(workerType, "3001", Map.of("workerId", "3001", "name", "接单者乙",
                "reliabilityScore", 90d));
        store.upsertNode(skillType, "1", Map.of("skillCode", "1", "name", "搬家"));
        store.upsertNode(skillType, "2", Map.of("skillCode", "2", "name", "打包"));
        Map<String, Object> area = new LinkedHashMap<>();
        area.put("areaCode", "1");
        area.put("name", "城东");
        area.put("centerLng", 116.4012);
        area.put("centerLat", 39.9099);
        store.upsertNode(areaType, "1", area);
        // 接单者能覆盖该区域、会两项技能
        store.upsertEdge(workerType, "3001", relation("SERVES"), "1", null);
        store.upsertEdge(workerType, "3001", relation("HAS_SKILL"), "1", Map.of("level", 5));
        store.upsertEdge(workerType, "3001", relation("HAS_SKILL"), "2", Map.of("level", 4));
    }

    private RelationTypeRef relation(String key) {
        return catalog.relation(key).orElseThrow();
    }

    /** 发布事件载荷：与 service-dispatch 的 payload 声明逐字对应。 */
    /**
     * 发布一条任务事件。
     *
     * <p>先把任务节点建出来：执行器对 {@code relation.upsert} 的策略是"两端不自动建点"
     * （边指向不存在的节点说明上游数据有问题，静默建点会留下只有 id 的空壳），
     * 而 {@code TASK_PUBLISHED} 的第一条 effect 就是 {@code PUBLISHES} 边。
     * 真实链路上任务节点由上游同步先建，这里照做而不是改执行器策略。
     */
    private void publish(String taskId, String occurredAt) {
        if (!store.nodeExists(taskType, taskId)) {
            store.upsertNode(taskType, taskId, Map.of("taskId", taskId));
        }
        ingest.ingest("TASK_PUBLISHED", published(taskId, occurredAt));
    }

    private Map<String, Object> published(String taskId, String occurredAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId);
        payload.put("requesterId", "r-1");
        payload.put("skillCode", "1");
        payload.put("budget", 50d);
        payload.put("areaCode", "1");
        payload.put("lng", 116.4012);
        payload.put("lat", 39.9099);
        payload.put("status", "published");
        payload.put("occurredAt", occurredAt);
        return payload;
    }

    private Map<String, Object> accepted(String taskId, String workerId, String occurredAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId);
        payload.put("workerId", workerId);
        payload.put("quotePrice", 45d);
        payload.put("status", "accepted");
        payload.put("occurredAt", occurredAt);
        return payload;
    }

    private Map<String, Object> completed(String taskId, String workerId, String finishedAt, String occurredAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId);
        payload.put("workerId", workerId);
        payload.put("costSeconds", 1800);
        payload.put("finishedAt", finishedAt);
        payload.put("status", "completed");
        payload.put("occurredAt", occurredAt);
        return payload;
    }

    private Map<String, Object> cancelled(String taskId, String occurredAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId);
        payload.put("requesterId", "r-1");
        payload.put("reason", "requester");
        payload.put("status", "cancelled");
        payload.put("occurredAt", occurredAt);
        return payload;
    }

    private Map<String, Object> review(String taskId, String occurredAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId);
        payload.put("reviewerRole", "requester");
        payload.put("reviewerId", "r-1");
        payload.put("workerId", "3001");
        payload.put("stars", 5);
        payload.put("punctual", 1);
        payload.put("attitude", 1);
        payload.put("occurredAt", occurredAt);
        return payload;
    }

    // ---------------------------------------------------------------- 读图

    private String status(String taskId) {
        return store.nodeProps(taskType, taskId).get("status") instanceof String s ? s : null;
    }

    private Map<String, Object> taskProps(String taskId) {
        return store.nodeProps(taskType, taskId);
    }

    private List<GraphEdge> edgesOf(String fromRaw, GraphTypeRef fromType, String relKey) {
        GraphView view = store.findSubgraph(fromType, fromRaw, 1, 200);
        return view.getEdges().stream().filter(e -> relKey.equals(e.getType())).toList();
    }

    private long openAccepts(String workerId, String taskId) {
        return edgesOf(workerId, workerType, "ACCEPTS").stream()
                .filter(e -> taskType.globalId(taskId).equals(e.getTarget()))
                .filter(e -> {
                    Object validTo = e.getProps().get("validTo");
                    return validTo == null || String.valueOf(validTo).isEmpty();
                })
                .count();
    }

    // ---------------------------------------------------------------- 用例

    @Test
    @DisplayName("E-01 发布到接单：status 变 accepted，ACCEPTS 段落库并带 acceptAt")
    void publishThenAccept() {
        publish("9001", T0);
        assertEquals("published", status("9001"), "发布后状态为 published");

        ingest.ingest("TASK_ACCEPTED", accepted("9001", "3001", T1));
        assertEquals("accepted", status("9001"), "接单后状态为 accepted");

        List<GraphEdge> accepts = edgesOf("3001", workerType, "ACCEPTS");
        assertEquals(1, accepts.size(), "ACCEPTS 边必须落库");
        assertEquals(taskType.globalId("9001"), accepts.get(0).getTarget());
        assertEquals(T1, accepts.get(0).getProps().get("validFrom"), "validFrom 取 occurredAt");
        assertEquals(T1, accepts.get(0).getProps().get("acceptAt"));
        assertEquals(45d, ((Number) accepts.get(0).getProps().get("quotePrice")).doubleValue(), 1e-9);

        // worker.acceptCount 是 delta，接一次记 1
        assertEquals(1d, ((Number) store.nodeProps(workerType, "3001").get("acceptCount")).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("E-02 接单到完成：status 变 completed，finishCount+1，ACCEPTS 段被关闭而不是删除")
    void acceptThenComplete() {
        publish("9002", T0);
        ingest.ingest("TASK_ACCEPTED", accepted("9002", "3001", T1));
        ingest.ingest("TASK_COMPLETED", completed("9002", "3001", T2, T2));

        assertEquals("completed", status("9002"));
        assertEquals(1d, ((Number) store.nodeProps(workerType, "3001").get("finishCount")).doubleValue(), 1e-9);

        List<GraphEdge> accepts = edgesOf("3001", workerType, "ACCEPTS");
        assertEquals(1, accepts.size(), "关边不删边，历史段仍在图里");
        assertEquals(T2, accepts.get(0).getProps().get("validTo"), "validTo 取 finishedAt");
        assertEquals(0, openAccepts("3001", "9002"), "完成后不再有未关闭的接单段");
    }

    @Test
    @DisplayName("E-03 完整闭环：发布→匹配→接单→完成→评价，成功后图与读侧一致")
    void fullLoop() {
        publish("9003", T0);

        // 匹配：任务还开放，能排出候选
        MatchResponseVO before = matchService.match("9003", 10, AT);
        assertEquals(taskType.globalId("9003"), before.getTaskId());
        assertTrue(before.getItems().stream().anyMatch(i -> workerType.globalId("3001").equals(i.getWorkerId())),
                "接单者应进候选：" + before.getItems());

        ingest.ingest("TASK_ACCEPTED", accepted("9003", "3001", T1));
        ingest.ingest("TASK_COMPLETED", completed("9003", "3001", T2, T2));
        ingest.ingest("REVIEW_SUBMITTED", review("9003", T2));

        assertEquals("completed", status("9003"), "评价不改状态，仍在 completed");
        Map<String, Object> props = taskProps("9003");
        assertEquals(5d, ((Number) props.get("stars")).doubleValue(), 1e-9, "评价并入完成段后由评价事件补齐");
        assertEquals(1d, ((Number) props.get("punctual")).doubleValue(), 1e-9);
        assertEquals(1d, ((Number) props.get("attitude")).doubleValue(), 1e-9);

        // 评价落成 REVIEWS 边，reviewer 指向任务
        List<GraphEdge> reviews = edgesOf("r-1", requesterType, "REVIEWS");
        assertEquals(1, reviews.size(), "评价关系必须落库");
        assertEquals(taskType.globalId("9003"), reviews.get(0).getTarget());
        assertEquals(5, ((Number) reviews.get(0).getProps().get("stars")).intValue());
    }

    @Test
    @DisplayName("E-04 已取消再接单：40001，且不写 ACCEPTS 边")
    void acceptCancelledRejected() {
        publish("9004", T0);
        ingest.ingest("TASK_CANCELLED", cancelled("9004", T1));

        BizException e = assertThrows(BizException.class,
                () -> ingest.ingest("TASK_ACCEPTED", accepted("9004", "3001", T2)));
        assertEquals(40001, e.getCode());
        assertTrue(e.getMessage().contains("cancelled"), "消息要带当前状态：" + e.getMessage());
        assertTrue(e.getMessage().contains("TASK_ACCEPTED"), "消息要带被拒的事件：" + e.getMessage());

        assertEquals("cancelled", status("9004"), "被拒后状态不变");
        assertEquals(0, edgesOf("3001", workerType, "ACCEPTS").size(), "拒收不能留下半条边");
    }

    @Test
    @DisplayName("E-05 未接单直接完成：40001，不写 finishCount")
    void completeWithoutAcceptRejected() {
        publish("9005", T0);

        BizException e = assertThrows(BizException.class,
                () -> ingest.ingest("TASK_COMPLETED", completed("9005", "3001", T2, T2)));
        assertEquals(40001, e.getCode());
        assertTrue(e.getMessage().contains("published"), "消息要带当前状态：" + e.getMessage());
        assertEquals("published", status("9005"));
        assertFalse(store.nodeProps(workerType, "3001").containsKey("finishCount"),
                "被拒的事件不能写任何属性");
    }

    @Test
    @DisplayName("E-06 终态重复事件：幂等键吞掉重复投递，状态不变且不重复累加")
    void terminalDuplicateSwallowed() {
        publish("9006", T0);
        ingest.ingest("TASK_ACCEPTED", accepted("9006", "3001", T1));
        EventLogFake log = new EventLogFake();
        // 走带事件日志的执行器，才测得到幂等键那条路径
        SceneEventExecutorHarness harness = new SceneEventExecutorHarness(log);

        SceneEffectExecutor.ExecutionResult first = harness.run("TASK_COMPLETED", completed("9006", "3001", T2, T2));
        SceneEffectExecutor.ExecutionResult second = harness.run("TASK_COMPLETED", completed("9006", "3001", T2, T2));
        assertFalse(first.duplicate(), "第一次投递应执行");
        assertTrue(second.duplicate(), "同键重复投递应被幂等吞掉");
        assertEquals("completed", status("9006"));
        assertEquals(1d, ((Number) store.nodeProps(workerType, "3001").get("finishCount")).doubleValue(), 1e-9,
                "重复投递不能把 finishCount 加两次");
    }

    @Test
    @DisplayName("E-07 候选池过滤：已接单的任务不再推荐，onlyOpen=false 时才放行")
    void acceptedTaskNotRecommended() {
        publish("9007", T0);
        ingest.ingest("TASK_ACCEPTED", accepted("9007", "3001", T1));

        BizException e = assertThrows(BizException.class, () -> matchService.match("9007", 10, AT));
        assertEquals(40001, e.getCode(), "已接单的任务不该再推人");
        assertTrue(e.getMessage().contains("accepted"), e.getMessage());

        // 显式关掉过滤：供对账排查，不抛错
        MatchResponseVO raw = matchService.match("9007", 10, false);
        assertNotNull(raw, "onlyOpen=false 时不按状态过滤");
    }

    @Test
    @DisplayName("E-08 取消回滚：published 与 accepted 都能取消，completed 不能")
    void cancelFromOpenStatesOnly() {
        publish("9008", T0);
        ingest.ingest("TASK_CANCELLED", cancelled("9008", T1));
        assertEquals("cancelled", status("9008"), "published 可以取消");

        publish("9009", T0);
        ingest.ingest("TASK_ACCEPTED", accepted("9009", "3001", T1));
        ingest.ingest("TASK_CANCELLED", cancelled("9009", T2));
        assertEquals("cancelled", status("9009"), "accepted 可以取消");

        publish("9010", T0);
        ingest.ingest("TASK_ACCEPTED", accepted("9010", "3001", T1));
        ingest.ingest("TASK_COMPLETED", completed("9010", "3001", T2, T2));
        BizException e = assertThrows(BizException.class,
                () -> ingest.ingest("TASK_CANCELLED", cancelled("9010", T2)));
        assertEquals(40001, e.getCode(), "completed 是终态，不能再取消");
        assertTrue(e.getMessage().contains("终态"), e.getMessage());
        assertEquals("completed", status("9010"));
    }

    @Test
    @DisplayName("E-09 评价缺字段：stars 缺失时拒收，不写 0 也不落半条评价边")
    void reviewMissingFieldRejected() {
        publish("9011", T0);
        ingest.ingest("TASK_ACCEPTED", accepted("9011", "3001", T1));
        ingest.ingest("TASK_COMPLETED", completed("9011", "3001", T2, T2));

        Map<String, Object> partial = review("9011", T2);
        partial.remove("stars");
        assertThrows(Exception.class, () -> ingest.ingest("REVIEW_SUBMITTED", partial),
                "缺 stars 应拒收：写 0 会把'没评价'混成'评价极差'");

        assertFalse(taskProps("9011").containsKey("stars"), "拒收后不能留下 stars=0");
        assertEquals(0, edgesOf("r-1", requesterType, "REVIEWS").size(), "拒收不能留下半条评价边");
        assertEquals("completed", status("9011"), "评价失败不影响已完成的状态");
    }

    @Test
    @DisplayName("E-10 并发接单：同一任务两个接单者同时接，只有一个成功")
    void concurrentAcceptOnlyOneWins() throws Exception {
        store.upsertNode(workerType, "3002", Map.of("workerId", "3002", "name", "接单者丙",
                "reliabilityScore", 80d));
        store.upsertEdge(workerType, "3002", relation("SERVES"), "1", null);
        publish("9012", T0);

        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger ok = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger rejected = new java.util.concurrent.atomic.AtomicInteger();
        Runnable a = () -> acceptLane(start, "3001", ok, rejected);
        Runnable b = () -> acceptLane(start, "3002", ok, rejected);
        Thread t1 = new Thread(a);
        Thread t2 = new Thread(b);
        t1.start();
        t2.start();
        start.countDown();
        t1.join(10_000);
        t2.join(10_000);

        assertEquals(1, ok.get(), "只能有一个接单成功");
        assertEquals(1, rejected.get(), "另一个必须被状态机拒掉");
        assertEquals("accepted", status("9012"));
        assertEquals(1, openAccepts("3001", "9012") + openAccepts("3002", "9012"),
                "ACCEPTS 只能有一段");
    }

    private void acceptLane(java.util.concurrent.CountDownLatch start, String workerId,
                            java.util.concurrent.atomic.AtomicInteger ok,
                            java.util.concurrent.atomic.AtomicInteger rejected) {
        try {
            start.await(5, java.util.concurrent.TimeUnit.SECONDS);
            ingest.ingest("TASK_ACCEPTED", accepted("9012", workerId, T1));
            ok.incrementAndGet();
        } catch (BizException e) {
            rejected.incrementAndGet();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- 幂等测试用的小工具

    /** 极简事件日志替身：只为让执行器走幂等键路径，不碰数据库。 */
    private static final class EventLogFake extends com.campus.graph.dao.EventLogDao {
        private final java.util.Set<String> claimed = new java.util.HashSet<>();

        private EventLogFake() {
            super(null);
        }

        @Override
        public boolean tryClaim(String eventKey, String sceneId, String eventType,
                                Instant occurredAt, String traceId) {
            return claimed.add(eventKey);
        }

        @Override
        public void markApplied(String eventKey) {
        }

        @Override
        public void markFailed(String eventKey, String detail) {
        }
    }

    /** 用带事件日志的执行器跑单条事件，供幂等用例验证"重复投递被吞"。 */
    private final class SceneEventExecutorHarness {
        private final SceneEffectExecutor exec;

        private SceneEventExecutorHarness(EventLogFake log) {
            this.exec = new SceneEffectExecutor(sceneTypes.sceneOrNull(), store, log);
        }

        private SceneEffectExecutor.ExecutionResult run(String eventType, Map<String, Object> payload) {
            return exec.execute(eventType, payload);
        }
    }
}
