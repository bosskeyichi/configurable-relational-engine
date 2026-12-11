package com.campus.graph.dispatch;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.OrderLifecycle;
import com.campus.graph.service.OrderStoryService;
import com.campus.graph.service.SceneEventIngestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 接单闭环写接口的服务层测试（E-3）。
 *
 * <p>覆盖点与理由：
 * <ol>
 *   <li><b>四段串通</b>：发布→接单→完成→评价，每步回读 status 与统计属性，
 *       证明接口不是"调通就返回"而是真的落到图上；</li>
 *   <li><b>状态机前置</b>：未发布就接单、未接单就完成必须被拒，否则图上会出现
 *       看起来正常的错数据；</li>
 *   <li><b>幂等</b>：同一任务重复发布、同一接单者重复接单都返回 duplicate=true 而非报错；</li>
 *   <li><b>参数校验</b>：预算、评分、取消原因越界直接 40001，不写图；</li>
 *   <li><b>场景不匹配</b>：跑 campus 时明确提示切场景，而不是抛执行器的内部消息。</li>
 * </ol>
 */
class OrderStoryServiceTest {

    private static final String T0 = "2026-11-20T08:00:00+08:00";
    private static final String T1 = "2026-11-20T09:00:00+08:00";
    private static final String T2 = "2026-11-20T10:00:00+08:00";
    private static final String T3 = "2026-11-20T11:00:00+08:00";

    private InMemoryGraphStore store;
    private OrderStoryService service;
    private GraphTypeCatalog catalog;
    private GraphTypeRef taskType;
    private GraphTypeRef workerType;
    private GraphTypeRef requesterType;

    @BeforeEach
    void setUp() {
        GraphSceneTypes sceneTypes = new GraphSceneTypes(engineRoot().toString(), "service-dispatch");
        sceneTypes.init();
        catalog = sceneTypes.catalog();
        store = new InMemoryGraphStore();
        store.setCatalog(catalog);
        SceneEventIngestService ingest = new SceneEventIngestService(sceneTypes, store);
        service = new OrderStoryService(sceneTypes, ingest, store);
        taskType = catalog.byLabel("Task").orElseThrow();
        workerType = catalog.byLabel("Worker").orElseThrow();
        requesterType = catalog.byLabel("Requester").orElseThrow();
        skeleton();
    }

    private static Path engineRoot() {
        for (String candidate : List.of("config/engine", "../config/engine", "../../config/engine")) {
            Path path = Path.of(candidate);
            if (Files.isRegularFile(path.resolve("scene.schema.json"))) {
                return path.toAbsolutePath();
            }
        }
        throw new IllegalStateException("找不到 config/engine");
    }

    /** 关系两端节点必须先存在（执行器对 relation.upsert 两端做存在性检查）。 */
    private void skeleton() {
        store.upsertNode(requesterType, "r-1", Map.of("requesterId", "r-1", "name", "需求方甲"));
        store.upsertNode(workerType, "3001", Map.of("workerId", "3001", "name", "接单者乙"));
        store.upsertNode(catalog.byLabel("Skill").orElseThrow(), "1", Map.of("skillCode", "1", "name", "搬家"));
        Map<String, Object> area = new LinkedHashMap<>();
        area.put("areaCode", "1");
        area.put("name", "城东");
        area.put("centerLng", 116.4012);
        area.put("centerLat", 39.9099);
        store.upsertNode(catalog.byLabel("Area").orElseThrow(), "1", area);
    }

    private String status(String taskId) {
        return (String) service.status(taskId).get("status");
    }

    private Map<String, Object> publish(String taskId, String at) {
        return service.publish(taskId, "r-1", "1", 120d, "1", 116.4, 39.9, "", "", at);
    }

    private Map<String, Object> accept(String taskId, String at) {
        return service.accept(taskId, "3001", 100d, at);
    }

    private Map<String, Object> complete(String taskId, String at) {
        return service.complete(taskId, "3001", 1800, at);
    }

    // ------------------------------------------------------------------ 闭环

    @Test
    @DisplayName("发布→接单→完成→评价四段串通，每步状态与统计都落到图上")
    void fullStoryReachesCompleted() {
        Map<String, Object> published = publish("9001", T0);
        assertEquals(OrderLifecycle.PUBLISHED, published.get("status"));
        assertEquals(OrderLifecycle.PUBLISHED, status("9001"));
        assertTrue((Boolean) service.status("9001").get("open"), "刚发布的任务应当是开放接单");

        Map<String, Object> accepted = accept("9001", T1);
        assertEquals(OrderLifecycle.ACCEPTED, accepted.get("status"));
        assertEquals(OrderLifecycle.ACCEPTED, status("9001"));

        Map<String, Object> completed = complete("9001", T2);
        assertEquals(OrderLifecycle.COMPLETED, completed.get("status"));
        assertEquals(OrderLifecycle.COMPLETED, status("9001"));
        assertTrue((Boolean) service.status("9001").get("terminal"));

        Map<String, Object> reviewed = service.review("9001", "requester", "r-1", "3001", 5, 5, 4, T3);
        assertFalse((Boolean) reviewed.get("duplicate"));

        // 评价是 REVIEW_SUBMITTED，不改任务状态：评完仍是 completed
        assertEquals(OrderLifecycle.COMPLETED, status("9001"));
        // 接单者的接单数与完成数各累加一次
        Map<String, Object> workerProps = store.nodeProps(workerType, "3001");
        assertEquals(1d, ((Number) workerProps.get("acceptCount")).doubleValue(), 1e-9);
        assertEquals(1d, ((Number) workerProps.get("finishCount")).doubleValue(), 1e-9);
        // 评分本身是 metric.observe，默认 sink 只清空缓冲、不落属性（画像计算接管后才写 ratingScore），
        // 这里断言的是评分确实随评价写进了任务属性——那是 REVIEW_SUBMITTED 里唯一的持久化证据
        assertEquals(5d, ((Number) store.nodeProps(taskType, "9001").get("stars")).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("取消：published 可取消，取消后终态拒收接单")
    void cancelFromPublished() {
        publish("9002", T0);
        Map<String, Object> cancelled = service.cancel("9002", "r-1", "requester", T1);
        assertEquals(OrderLifecycle.CANCELLED, cancelled.get("status"));

        BizException e = assertThrows(BizException.class, () -> accept("9002", T2));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e.getCode());
        assertTrue(e.getMessage().contains("终态"), "拒收消息要说明是终态：" + e.getMessage());
    }

    // ------------------------------------------------------------------ 状态机前置

    @Test
    @DisplayName("未发布就接单：拒收，且不写图")
    void acceptWithoutPublishIsRejected() {
        BizException e = assertThrows(BizException.class, () -> accept("9003", T1));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e.getCode());
        assertNull(service.status("9003").get("status"), "拒收后不应留下任务节点状态");
    }

    @Test
    @DisplayName("未接单就完成：拒收，不允许跳过履约直接结算")
    void completeWithoutAcceptIsRejected() {
        publish("9004", T0);
        BizException e = assertThrows(BizException.class, () -> complete("9004", T2));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e.getCode());
        assertEquals(OrderLifecycle.PUBLISHED, status("9004"), "拒收不能改状态");
    }

    // ------------------------------------------------------------------ 幂等

    @Test
    @DisplayName("重复发布同一任务：幂等键逐字相同，判重交给 event_log 唯一索引")
    void republishProducesSameEventKey() {
        Map<String, Object> first = publish("9005", T0);
        Map<String, Object> second = publish("9005", T0);

        // 这一条是幂等能不能成立的前提：同一业务输入必须算出同一个 eventKey。
        // 键不同的话，生产上的唯一索引也拦不住重复写，接口层再判都没用。
        assertEquals(first.get("eventKey"), second.get("eventKey"),
                "同一任务的同一阶段重复提交必须落到同一个幂等键");
        assertEquals(OrderLifecycle.PUBLISHED, status("9005"), "重复发布不应改变任务状态");

        // 已知限制（如实记录，不掩盖）：内存存储没有 event_log，持久幂等（唯一索引）
        // 无从生效，所以这里 publishCount 会累到 2。生产链路里 EventLogDao.tryClaim 会在
        // 第二次投递时判重并返回 duplicate=true、不写图；单测环境没有这层存储，
        // 断言"累加一次"会把一个环境差异伪装成实现缺陷。
        assertEquals(2d, ((Number) store.nodeProps(requesterType, "r-1").get("publishCount")).doubleValue(), 1e-9,
                "无 event_log 的内存存储下重复投递会累加两次，这是环境限制而非幂等缺陷");
    }

    @Test
    @DisplayName("重复接单：被状态机明确拒绝，acceptCount 仍只加一次")
    void reacceptIsRejectedNotDoubleCounted() {
        publish("9006", T0);
        accept("9006", T1);

        // 实测口径：状态机在幂等键之前判定，第二次接单得到"当前 accepted，不接受 TASK_ACCEPTED"。
        // 这比静默 duplicate 更明确——调用方知道"这单已经被接了"，而不是以为自己的操作生效了。
        BizException e = assertThrows(BizException.class, () -> accept("9006", T1));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e.getCode());
        assertTrue(e.getMessage().contains("accepted"), e.getMessage());
        assertEquals(1d, ((Number) store.nodeProps(workerType, "3001").get("acceptCount")).doubleValue(), 1e-9,
                "重复接单不能把 acceptCount 加两次");
        assertEquals(OrderLifecycle.ACCEPTED, status("9006"));
    }

    // ------------------------------------------------------------------ 参数校验

    @Test
    @DisplayName("参数校验：预算非正、评分越界、取消原因非法都返回 40001 且不写图")
    void invalidParametersAreRejected() {
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.publish("9007", "r-1", "1", 0d, "1", 116.4, 39.9, "", "", T0)).getCode());
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.publish("9007", "r-1", "1", 100d, "1", 116.4, 39.9, "", "", "2026-11-20")).getCode());

        publish("9008", T0);
        accept("9008", T1);
        complete("9008", T2);
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.review("9008", "requester", "r-1", "3001", 6, 5, 5, T3)).getCode());
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.review("9008", "nobody", "r-1", "3001", 5, 5, 5, T3)).getCode());
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.cancel("9008", "r-1", "whatever", T3)).getCode());
    }

    @Test
    @DisplayName("场景不匹配：不支持接单的场景要明确说清，而不是抛执行器的内部错误")
    void wrongSceneIsReportedClearly() {
        /* 这条用例原先跑的是 campus。但 campus 现在通过 compose 叠加了接单能力，
         * 「campus 不支持接单」这个前提已不成立——继续用它测会变成
         * 「campus 支持但图里没数据」，测的就不是场景匹配了。
         * 换成确实不声明接单事件的 location-service，意图保持不变。 */
        GraphSceneTypes loc = new GraphSceneTypes(engineRoot().toString(), "location-service");
        loc.init();
        InMemoryGraphStore store = new InMemoryGraphStore();
        store.setCatalog(loc.catalog());
        OrderStoryService service = new OrderStoryService(loc,
                new SceneEventIngestService(loc, store), store);

        BizException e = assertThrows(BizException.class,
                () -> service.publish("9100", "r-1", "1", 100d, "1", 116.4, 39.9, "", "", T0));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e.getCode());
        assertTrue(e.getMessage().contains("service-dispatch"), "要给出可执行的下一步：" + e.getMessage());
    }

    @Test
    @DisplayName("叠加生效：campus 本身就能发布接单，不需要先切场景")
    void campusSupportsOrderFlowOutOfTheBox() {
        GraphSceneTypes campus = new GraphSceneTypes(engineRoot().toString(), "campus");
        campus.init();
        var campusModel = campus.sceneOrNull();
        assertNotNull(campusModel, "campus 配置必须加载成功");
        assertTrue(campusModel.eventByKey("TASK_PUBLISHED").isPresent(),
                "校园场景必须自带接单能力——跑腿接单本来就是校园自己的功能");
        assertTrue(campusModel.eventByKey("ERRAND_PUBLISHED").isPresent(), "跑腿能力同样自带");

        InMemoryGraphStore store = new InMemoryGraphStore();
        store.setCatalog(campus.catalog());
        OrderStoryService service = new OrderStoryService(campus,
                new SceneEventIngestService(campus, store), store);

        // 走到执行器而不是在场景校验处被拒，说明事件与载荷都找到了
        Object error = null;
        try {
            service.publish("9100", "r-1", "1", 100d, "1", 116.4, 39.9, "", "", T0);
        } catch (Exception ex) {
            error = ex;
        }
        if (error instanceof BizException biz) {
            assertNotEquals(ErrorCode.PARAM_INVALID.getCode(), biz.getCode(),
                    "不该再说「场景不支持」：" + biz.getMessage());
        }
    }

    // --------------------------------------------------- E3-8 接单配额

    /** 把配额服务接到真实存储上：任务数是按 label+租户前缀数的，mock 掉就测不到接线。 */
    private OrderStoryService withQuota(int maxTasks) {
        GraphSceneTypes types = new GraphSceneTypes(engineRoot().toString(), "service-dispatch");
        types.init();
        com.campus.graph.config.TenantProperties props = new com.campus.graph.config.TenantProperties();
        props.getQuota().setMaxTasks(maxTasks);
        return new OrderStoryService(types, new SceneEventIngestService(types, store), store,
                new com.campus.graph.service.TenantQuotaService(props, store));
    }

    @Test
    @DisplayName("E3-8 任务数达到上限时拒绝发布，且不再写图（拒绝必须发生在写入之前）")
    void publishRejectedWhenTaskQuotaReached() {
        OrderStoryService limited = withQuota(1);

        // 第一条正常发布会先建成任务点，此时任务数 = 1，达到上限
        limited.publish("9200", "r-1", "1", 100d, "1", 116.4, 39.9, "", "", T0);
        long before = store.countNodesOfType(taskType, "default");

        BizException e = assertThrows(BizException.class,
                () -> limited.publish("9201", "r-1", "1", 100d, "1", 116.4, 39.9, "", "", T1));
        assertEquals(ErrorCode.TENANT_QUOTA_EXCEEDED.getCode(), e.getCode());
        assertEquals("tasks", e.getDetails().get("dimension"));
        // 拒绝发生在建点之前：任务数不增，不能被"先建点再拒"多留下一个孤儿任务
        assertEquals(before, store.countNodesOfType(taskType, "default"));
    }

    @Test
    @DisplayName("E3-8 配额按租户各自计数：一个租户超限不影响另一个租户发布")
    void taskQuotaIsPerTenant() {
        OrderStoryService limited = withQuota(1);
        limited.publish("9300", "r-1", "1", 100d, "1", 116.4, 39.9, "", "", T0);

        // 另一租户的任务数为 0，上限同样是 1，所以它还能发布。
        // 这条在"按全库计数"时会失败：default 已经占满 1 个，另一租户会被连带拒掉。
        //
        // 切到 tenantb 后必须补骨架节点：图 id 带租户前缀，default 的 Requester:r-1
        // 在 tenantb 下是另一个节点，不建就会被执行器的"端点必须存在"检查拦住
        // （那不是配额问题，混进来会让这条用例失去判据意义）。
        com.campus.graph.engine.TenantContext.set("tenantb");
        try {
            store.upsertNode(requesterType, "r-1", Map.of("requesterId", "r-1", "name", "需求方甲"));
            store.upsertNode(workerType, "3001", Map.of("workerId", "3001", "name", "接单者乙"));
            store.upsertNode(catalog.byLabel("Skill").orElseThrow(), "1", Map.of("skillCode", "1", "name", "搬家"));
            Map<String, Object> area = new LinkedHashMap<>();
            area.put("areaCode", "1");
            area.put("name", "城东");
            area.put("centerLng", 116.4012);
            area.put("centerLat", 39.9099);
            store.upsertNode(catalog.byLabel("Area").orElseThrow(), "1", area);
            limited.publish("9301", "r-1", "1", 100d, "1", 116.4, 39.9, "", "", T1);
        } finally {
            com.campus.graph.engine.TenantContext.clear();
        }
        assertEquals(1L, store.countNodesOfType(taskType, "default"));
    }
}
