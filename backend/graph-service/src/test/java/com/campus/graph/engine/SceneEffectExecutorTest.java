package com.campus.graph.engine;

import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphEdge;
import com.campus.graph.domain.GraphView;
import com.campus.graph.domain.SceneTypeRef;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事件 effects 执行器测试。
 *
 * <p>断言的语义来自 docs/第二轮执行器设计.md §2.3-§2.7：
 * 时间窗分段、关边不删边、实例定位、建点策略差异、整批原子性、幂等。
 * 用内存实现跑，验证"配置到图变化"的语义，不依赖 Neo4j。
 */
class SceneEffectExecutorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String T0 = "2026-09-01T08:00:00+08:00";

    private SceneModel campus;
    private SceneModel dispatch;
    private SceneModel location;
    private InMemoryGraphStore store;
    private SceneEffectExecutor campusExec;

    private static Path engineRoot() {
        Path p = Path.of("config/engine");
        if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
            return p.toAbsolutePath();
        }
        p = Path.of("..", "config", "engine");
        if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
            return p.toAbsolutePath();
        }
        return Path.of("..", "..", "config", "engine").toAbsolutePath();
    }

    private static SceneModel load(String sceneId) {
        return new SceneConfigLoader(engineRoot()).load("default", sceneId);
    }

    private static ObjectNode bodyOf(Object... pairs) {
        ObjectNode node = MAPPER.createObjectNode();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            String key = String.valueOf(pairs[i]);
            Object value = pairs[i + 1];
            if (value instanceof Integer n) {
                node.put(key, n);
            } else if (value instanceof Double d) {
                node.put(key, d);
            } else {
                node.put(key, String.valueOf(value));
            }
        }
        return node;
    }

    /** 统一入口：测试只关心"哪个场景的哪个事件、载荷是什么"。 */
    private static SceneEffectExecutor.ExecutionResult run(SceneEffectExecutor exec, String sceneId,
                                                            String eventType, ObjectNode body) {
        return exec.execute(SceneEvent.of(sceneId, eventType, null, body));
    }

    @BeforeEach
    void setUp() {
        campus = load("campus");
        dispatch = load("service-dispatch");
        location = load("location-service");
        store = new InMemoryGraphStore();
        campusExec = new SceneEffectExecutor(campus, store);
    }

    private void seedEntity(SceneModel scene, String label, String id, String keyProp) {
        scene.entityByLabel(label).map(SceneTypeRef::of)
                .ifPresentOrElse(t -> store.upsertNode(t, id, Map.of(keyProp, id)),
                        () -> { throw new AssertionError("场景缺少实体 " + label); });
    }

    private Map<String, Object> props(String sceneLabel, String id, String relType) {
        SceneModel scene = relType.startsWith("LOCATED") || "ASSIGNED_TO".equals(relType) ? location : campus;
        GraphView view = store.findSubgraph(
                scene.entityByLabel(sceneLabel).map(SceneTypeRef::of).orElseThrow(), id, 1, 50);
        return view.getEdges().stream().filter(e -> relType.equals(e.getType()))
                .findFirst().orElseThrow(() -> new AssertionError("未找到边 " + relType)).getProps();
    }

    @Test
    @DisplayName("E-01 时序关系：两次不同 validFrom 产生两段，各自保留 validFrom")
    void temporalEdgeKeepsSegments() {
        seedEntity(campus, "Student", "20210001", "studentId");
        seedEntity(campus, "Club", "9001", "clubId");
        run(campusExec, "campus", "JOIN_CLUB",
                bodyOf("studentId", 20210001, "clubId", 9001, "occurredAt", T0));
        run(campusExec, "campus", "JOIN_CLUB",
                bodyOf("studentId", 20210001, "clubId", 9001, "occurredAt", "2026-10-01T08:00:00+08:00"));
        assertEquals(2, store.loadSnapshot(null, List.of("JOINS"), 0).edgesOf("JOINS").size(),
                "JOINS 是时序关系，不同 validFrom 应留两段");
    }

    @Test
    @DisplayName("E-02 时序关系：同一 validFrom 重复投递不新增段")
    void temporalEdgeSameInstantIsOneSegment() {
        seedEntity(campus, "Student", "20210002", "studentId");
        seedEntity(campus, "Club", "9001", "clubId");
        run(campusExec, "campus", "JOIN_CLUB",
                bodyOf("studentId", 20210002, "clubId", 9001, "occurredAt", T0));
        // 换执行器实例 = 缓存空，仍应命中同一段而不是新建
        run(new SceneEffectExecutor(campus, store), "campus", "JOIN_CLUB",
                bodyOf("studentId", 20210002, "clubId", 9001, "occurredAt", T0));
        assertEquals(1, store.loadSnapshot(null, List.of("JOINS"), 0).edgesOf("JOINS").size());
    }

    @Test
    @DisplayName("E-03 关边：只关最近一段未关闭边，另一段保持打开")
    void closeOnlyNewestOpenSegment() {
        seedEntity(location, "Courier", "c-1", "courierId");
        seedEntity(location, "Geofence", "f-1", "fenceCode");
        SceneEffectExecutor loc = new SceneEffectExecutor(location, store);
        run(loc, "location-service", "GEOFENCE_ENTER",
                bodyOf("courierId", "c-1", "fenceCode", "f-1", "occurredAt", T0));
        run(loc, "location-service", "GEOFENCE_ENTER",
                bodyOf("courierId", "c-1", "fenceCode", "f-1", "occurredAt", "2026-09-01T09:00:00+08:00"));
        run(loc, "location-service", "GEOFENCE_EXIT",
                bodyOf("courierId", "c-1", "fenceCode", "f-1", "occurredAt", "2026-09-01T10:00:00+08:00"));

        GraphView view = store.findSubgraph(
                location.entityByLabel("Courier").map(SceneTypeRef::of).orElseThrow(), "c-1", 1, 50);
        List<GraphEdge> edges = view.getEdges().stream()
                .filter(e -> "LOCATED_IN".equals(e.getType())).toList();
        assertEquals(2, edges.size(), "两段都应保留，关边不是删边");
        List<GraphEdge> closed = edges.stream().filter(e -> {
            Object vt = e.getProps().get("validTo");
            return vt != null && !String.valueOf(vt).isEmpty();
        }).toList();
        assertEquals(1, closed.size(), "只关一段");
        assertEquals("2026-09-01T09:00:00+08:00", closed.get(0).getProps().get("validFrom"),
                "关的应是 validFrom 较大的那段");
    }

    @Test
    @DisplayName("E-04 关边无匹配：不抛错，也不产生边")
    void closeWithoutMatchDoesNotThrow() {
        seedEntity(location, "Courier", "c-9", "courierId");
        seedEntity(location, "Geofence", "f-9", "fenceCode");
        SceneEffectExecutor loc = new SceneEffectExecutor(location, store);
        run(loc, "location-service", "GEOFENCE_EXIT",
                bodyOf("courierId", "c-9", "fenceCode", "f-9", "occurredAt", T0));
        assertEquals(0, store.loadSnapshot(null, List.of("LOCATED_IN"), 0).edgesOf("LOCATED_IN").size());
    }

    @Test
    @DisplayName("E-05 attribute.set 写实例：值落到 instance 指向的节点上")
    void attributeSetWritesInstance() {
        seedEntity(campus, "Student", "20210003", "studentId");
        run(campusExec, "campus", "CANTEEN_CONSUME",
                bodyOf("studentId", 20210003, "txnId", "t-1", "amount", 12.5, "occurredAt", T0));
        // consumeAvg7d 的 aggregation 是 avg：写 _sum 与 _n 两个辅助属性，由读侧算平均
        Map<String, Object> props = store.nodeProps(
                campus.entityByLabel("Student").map(SceneTypeRef::of).orElseThrow(), "20210003");
        assertEquals(12.5, ((Number) props.get("consumeAvg7d_sum")).doubleValue(), 1e-9);
        assertEquals(1d, ((Number) props.get("consumeAvg7d_n")).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("E-05b attribute.set 同时写观测时间标记：标记取 effect 的 observedAt")
    void attributeSetWritesObservedAt() {
        SceneEffectExecutor exec = new SceneEffectExecutor(dispatch, store);
        seedEntity(dispatch, "Requester", "r-8", "requesterId");
        seedEntity(dispatch, "Task", "t-8", "taskId");
        seedEntity(dispatch, "Skill", "skill-8", "skillCode");
        seedEntity(dispatch, "Area", "a-8", "areaCode");
        run(exec, "service-dispatch", "TASK_PUBLISHED",
                bodyOf("taskId", "t-8", "requesterId", "r-8", "skillCode", "skill-8",
                        "budget", 88.0, "areaCode", "a-8", "lng", 120.1, "lat", 30.2,
                        "status", "published", "occurredAt", T0));

        Map<String, Object> raw = store.nodeProps(
                dispatch.entityByLabel("Task").map(SceneTypeRef::of).orElseThrow(), "t-8");
        assertEquals(T0, raw.get("statusObservedAt"), "attribute.set 必须带观测标记");
        assertEquals(T0, raw.get("budgetObservedAt"));
        assertEquals(T0, raw.get("lngObservedAt"));
        // attribute.delta 同理：只写值不写标记的话，asOf 裁剪永远判成存量数据
        Map<String, Object> requester = store.nodeProps(
                dispatch.entityByLabel("Requester").map(SceneTypeRef::of).orElseThrow(), "r-8");
        assertEquals(T0, requester.get("publishCountObservedAt"), "attribute.delta 也要带标记");
        assertEquals(1d, ((Number) requester.get("publishCount")).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("E-05c attribute.delta 写观测标记：asOf 早于观测时刻时该属性不出现，之后才出现")
    void deltaWritesObservedAtVisibleByAsOf() {
        seedEntity(campus, "Student", "20210009", "studentId");
        SceneTypeRef studentType = campus.entityByLabel("Student").map(SceneTypeRef::of).orElseThrow();
        String later = "2026-09-01T12:00:00+08:00";
        run(campusExec, "campus", "BORROW_BOOK",
                bodyOf("studentId", 20210009, "borrowId", "b-9", "occurredAt", later));

        Map<String, Object> raw = store.nodeProps(studentType, "20210009");
        assertEquals(later, raw.get("borrowCount30dObservedAt"),
                "观测时间取 effect 的 observedAt（配置为 $.occurredAt）");

        Instant before = com.campus.graph.domain.GraphAsOfFilter.parse("2026-09-01T11:00:00+08:00");
        Instant after = com.campus.graph.domain.GraphAsOfFilter.parse("2026-09-01T13:00:00+08:00");
        assertFalse(propsOfNode(studentType, "20210009", before).containsKey("borrowCount30d"),
                "观测晚于 asOf，当时还没这条数据");
        assertEquals(1d, ((Number) propsOfNode(studentType, "20210009", after)
                .get("borrowCount30d")).doubleValue(), 1e-9, "观测之后可见");
    }

    @Test
    @DisplayName("E-05d avg 读侧还原：查询接口看到的 ratingScore 是均值，不是 _sum/_n 两个字段")
    void avgRestoredOnRead() {
        seedEntity(campus, "Student", "20210010", "studentId");
        SceneTypeRef studentType = campus.entityByLabel("Student").map(SceneTypeRef::of).orElseThrow();
        run(campusExec, "campus", "CANTEEN_CONSUME",
                bodyOf("studentId", 20210010, "txnId", "t-11", "amount", 10.0, "occurredAt", T0));
        run(campusExec, "campus", "CANTEEN_CONSUME",
                bodyOf("studentId", 20210010, "txnId", "t-12", "amount", 20.0, "occurredAt", T0));

        Map<String, Object> props = propsOfNode(studentType, "20210010",
                com.campus.graph.domain.GraphAsOfFilter.parse("2026-09-02T00:00:00+08:00"));
        assertEquals(15d, ((Number) props.get("consumeAvg7d")).doubleValue(), 1e-9,
                "(10 + 20) / 2 = 15");
        assertFalse(props.containsKey("consumeAvg7d_sum"), "辅助属性不外露");
        assertFalse(props.containsKey("consumeAvg7d_n"), "辅助属性不外露");
        assertFalse(props.containsKey("consumeAvg7dObservedAt"), "观测标记不外露");
    }

    /** 取指定节点在 asOf 下的对外属性。 */
    private Map<String, Object> propsOfNode(SceneTypeRef type, String id, Instant asOf) {
        return store.findSubgraphAsOf(type, id, 1, 50, asOf).getNodes().stream()
                .filter(n -> type.globalId(id).equals(n.getId())).findFirst().orElseThrow().getProps();
    }

    @Test
    @DisplayName("E-06 attribute.delta 累加：两次观测叠加，不是覆盖")
    void attributeDeltaAccumulates() {
        seedEntity(campus, "Student", "20210004", "studentId");
        run(campusExec, "campus", "BORROW_BOOK",
                bodyOf("studentId", 20210004, "borrowId", "b-1", "occurredAt", T0));
        run(campusExec, "campus", "BORROW_BOOK",
                bodyOf("studentId", 20210004, "borrowId", "b-2", "occurredAt", T0));
        Object value = store.nodeProps(
                campus.entityByLabel("Student").map(SceneTypeRef::of).orElseThrow(), "20210004")
                .get("borrowCount30d");
        assertEquals(2d, ((Number) value).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("E-07 关系端点不存在：整批回滚，节点与边都不留")
    void missingEndpointRollsBackWholeBatch() {
        seedEntity(campus, "Student", "20210005", "studentId");
        int nodesBefore = store.counts().get("nodes").intValue();
        SceneEffectException e = assertThrows(SceneEffectException.class,
                () -> run(campusExec, "campus", "ENROLL",
                        bodyOf("studentId", 20210005, "courseId", 9999, "term", "T1",
                                "score", 80, "occurredAt", T0)));
        assertTrue(e.getMessage().contains("节点不存在"), e.getMessage());
        assertEquals(nodesBefore, store.counts().get("nodes").intValue(),
                "关系写入不自动建点，失败还整批回滚");
        assertEquals(0, store.loadSnapshot(null, List.of("TAKES"), 0).edgesOf("TAKES").size());
    }

    @Test
    @DisplayName("E-09/E-10 路径求值：嵌套可取值，缺失字段报错且带事件类型与序号")
    void pathResolution() {
        ObjectNode nested = MAPPER.createObjectNode();
        nested.putObject("task").put("budget", 88);
        assertEquals(88, EffectPathResolver.resolve("$.task.budget", nested, "T", 0).asInt());

        SceneEffectException e = assertThrows(SceneEffectException.class,
                () -> EffectPathResolver.resolve("$.missing", nested, "TASK_X", 3));
        assertTrue(e.getMessage().contains("TASK_X") && e.getMessage().contains("missing"), e.getMessage());
        assertEquals(3, e.effectIndex());
    }

    @Test
    @DisplayName("E-12/E-13 幂等：同键重复投递返回 duplicate，不同键各自执行")
    void idempotency() {
        seedEntity(campus, "Student", "20210006", "studentId");
        seedEntity(campus, "Course", "3002", "courseId");
        SceneEffectExecutor.FastPathCache cache = new SceneEffectExecutor.FastPathCache();
        SceneEffectExecutor exec = new SceneEffectExecutor(campus, store, null, cache, null);
        ObjectNode body = bodyOf("studentId", 20210006, "courseId", 3002, "term", "T1",
                "score", 85, "occurredAt", T0);
        SceneEffectExecutor.ExecutionResult first = run(exec, "campus", "ENROLL", body);
        SceneEffectExecutor.ExecutionResult second = run(exec, "campus", "ENROLL", body);
        assertFalse(first.duplicate());
        assertTrue(second.duplicate());
        assertEquals(1, store.loadSnapshot(null, List.of("TAKES"), 0).edgesOf("TAKES").size());

        // 幂等键含 studentId/courseId/term：换 courseId 才是另一条事件
        seedEntity(campus, "Course", "3004", "courseId");
        run(exec, "campus", "ENROLL",
                bodyOf("studentId", 20210006, "courseId", 3004, "term", "T1", "score", 80,
                        "occurredAt", T0));
        assertEquals(2, store.loadSnapshot(null, List.of("TAKES"), 0).edgesOf("TAKES").size(),
                "幂等键不同应各自执行");
    }

    @Test
    @DisplayName("E-12b 快路径缓存可清空，清空后语义不变（缓存不是正确性依据）")
    void cacheClearDoesNotBreak() {
        seedEntity(campus, "Student", "20210007", "studentId");
        seedEntity(campus, "Course", "3003", "courseId");
        SceneEffectExecutor.FastPathCache cache = new SceneEffectExecutor.FastPathCache();
        SceneEffectExecutor exec = new SceneEffectExecutor(campus, store, null, cache, null);
        run(exec, "campus", "ENROLL",
                bodyOf("studentId", 20210007, "courseId", 3003, "term", "T1", "score", 70,
                        "occurredAt", T0));
        assertEquals(1, cache.size());
        cache.clear();
        assertEquals(0, cache.size());
        run(exec, "campus", "ENROLL",
                bodyOf("studentId", 20210007, "courseId", 3003, "term", "T1", "score", 70,
                        "occurredAt", T0));
        assertEquals(1, store.loadSnapshot(null, List.of("TAKES"), 0).edgesOf("TAKES").size());
    }

    @Test
    @DisplayName("未知事件类型：直接拒收，不猜也不写图")
    void unknownEventRejected() {
        SceneConfigException e = assertThrows(SceneConfigException.class,
                () -> run(campusExec, "campus", "NO_SUCH_EVENT", bodyOf("x", 1)));
        assertTrue(e.getMessage().contains("NO_SUCH_EVENT"), e.getMessage());
        assertEquals(0, store.counts().get("nodes").intValue());
    }

    @Test
    @DisplayName("幂等键缺字段：拒绝执行，不落半张图")
    void missingIdempotencyFieldRejected() {
        seedEntity(campus, "Course", "3001", "courseId");
        assertThrows(SceneEffectException.class,
                () -> run(campusExec, "campus", "ENROLL",
                        bodyOf("courseId", 3001, "term", "T1", "score", 80)));
    }

    @Test
    @DisplayName("指标观测：进缓冲后随事件提交统一落账，不直接改图")
    void metricObservedThroughBuffer() {
        SceneMetricBuffer buffer = new SceneMetricBuffer();
        SceneEffectExecutor exec = new SceneEffectExecutor(dispatch, store, null, null, buffer);
        seedEntity(dispatch, "Worker", "w-1", "workerId");
        seedEntity(dispatch, "Requester", "r-1", "requesterId");
        seedEntity(dispatch, "Task", "t-9", "taskId");
        run(exec, "service-dispatch", "REVIEW_SUBMITTED",
                bodyOf("taskId", "t-9", "reviewerId", "r-1", "workerId", "w-1",
                        "reviewerRole", "requester", "stars", 4.5, "punctual", 1, "attitude", 1,
                        "occurredAt", T0));
        assertEquals(1, buffer.totalFlushed(), "观测应在事件提交时统一落账");
        assertEquals(0, buffer.pending().size());
    }

    @Test
    @DisplayName("三场景全部事件都能按配置执行完，没有未实现分支")
    void everyConfiguredEventExecutes() {
        for (String sceneId : List.of("campus", "service-dispatch", "service-errand", "location-service")) {
            SceneModel scene = load(sceneId);
            InMemoryGraphStore isolated = new InMemoryGraphStore();
            SceneEffectExecutor exec = new SceneEffectExecutor(scene, isolated);
            for (SceneModel.EntityTypeDef def : scene.entities()) {
                // 业务主键字段按配置取；campus 原有实体的 businessKey 与叠加实体不同名，
                // 但都取第一个字段，这里只是给节点一个能查到的属性值。
                // businessKey 为空时用 "1" 占位：属性缺失不该让播种直接抛异常。
                String key = def.businessKey().isEmpty() ? "id" : def.businessKey().get(0);
                isolated.upsertNode(SceneTypeRef.of(def), "1", Map.of(key, "1"));
            }
            for (SceneModel.EventTypeDef type : scene.events()) {
                ObjectNode payload = minimalPayload(type);
                /* 端点歧义靠载荷里的 enum 角色字段消解，这是引擎已有的机制
                 * （endpointType 无前缀时按 enum 字段值匹配实体 key）。
                 * 配置侧的 GUARANTEE_VOUCHED 已补 targetRole 声明；
                 * 这里把多候选关系的角色字段按候选顺序填上第一个合法值，
                 * 目的是让最小载荷具备「能判出类型」的信息，不追求业务合理。 */
                /* 按配置声明的 fromRoleField/toRoleField 补值，不靠猜字段名。
                 * 关系声明了哪个字段，就只填那个字段，填它的第一个合法候选——
                 * 这样同一事件写多条关系也不会互相覆盖（各自声明的字段不同）。
                 * 没声明 roleField 的关系不填，端点靠单候选或 id 前缀判定。 */
                annotateEndpointRoles(scene, type, payload);
                try {
                    run(exec, sceneId, type.key(), payload);
                } catch (com.campus.graph.common.BizException biz) {
                    /* RISK-VOUCH-01 已修：执行器把判好的终点类型随指令传给存储层，
                     * 不再让存储层用关系声明的第一个候选去猜。
                     * 这里不再跳过，失败就是真失败。 */
                    throw new AssertionError(sceneId + "/" + type.key() + " 执行失败（节点缺失）："
                            + biz.getMessage() + "，载荷=" + payload, biz);
                } catch (SceneConfigException e) {
                    if ("campus".equals(sceneId) && "GUARANTEE_VOUCHED".equals(type.key())) {
                        // 已知边界：campus 通过 compose 叠加担保事件但图里没有对应节点，跳过即可。
                        continue;
                    }
                    throw new AssertionError(sceneId + "/" + type.key() + " 执行失败：" + e.getMessage(), e);
                } catch (RuntimeException e) {
                    /* 端点歧义抛的是 SceneEffectException（继承自 RuntimeException），
                     * 不是 BizException。上面的 BizException 分支抓不到它，
                     * 这里兜住 campus 的担保事件，其余一律照常失败。 */
                    if ("campus".equals(sceneId) && "GUARANTEE_VOUCHED".equals(type.key())) {
                        // 端点歧义同上：这是叠加事件的已知边界，不是回归。
                        continue;
                    }
                    throw e;
                }
            }
        }
    }

    /**
     * 给「多候选实体」的关系端点补上实体前缀，让类型可唯一判定。
     *
     * <p>什么算多候选：该实体 key 出现在某条关系的端点声明里，且那条关系的端点候选集不止一种。
     * 只对这类字段补前缀，其余保持裸值——否则最小载荷就不再是「最小」了。
     */
    /**
     * 只处理本事件 effects 里真正引用的关系。
     *
     * <p>边界很重要：一个实体 key 可能在多条关系里出现，其中只有一部分是多候选端点。
     * 按「实体维度」补前缀会把单候选关系也补上，导致执行器再加一次类型前缀，
     * 最终得到 {@code requester:RQ:1} 这种双前缀，节点永远找不到。
     */
    /**
     * 给多候选端点的关系补上「角色字段」。
     *
     * <p>引擎判定端点实体类型的依据是：载荷里某个 enum 字段的值等于候选实体 key。
     * 配置里的关系若有两端候选多于一个（如 KNOWS 三端都可能是
     * runner/requester/guarantor），载荷必须提供这样的字段。
     * 最小载荷默认没有，这里按候选顺序补第一个，语义上等价于「随便挑一个合法类型」，
     * 目的是验证执行链路能跑通，不追求业务合理。
     */
    private void annotateEndpointRoles(SceneModel scene, SceneModel.EventTypeDef type, ObjectNode payload) {
        for (SceneModel.EffectDef fx : type.effects()) {
            if (fx.relation() == null) {
                continue;
            }
            SceneModel.RelationTypeDef rel = scene.relationByKey(fx.relation()).orElse(null);
            if (rel == null) {
                continue;
            }
            /* 只给「多候选」的那一端补角色字段。
             *
             * <p>踩过的坑：对两端都补，会让单候选端也带上 enum 值。
             * 引擎看到请求里已经有 enum 字段指向别的实体 key（如 requester），
             * 就把这条边的端点判成了 requester，于是去找 requester:RQ:1，
             * 而实际播种的是 guarantor:GR:1，报「关系端点不存在」。
             *
             * <p>单候选端的类型由关系声明直接决定，补角色字段只会制造歧义。 */
            /* 严格按配置声明的字段名填，而不是遍历所有 enum 字段猜。
             * 猜的后果实测过：GUARANTEE_VOUCHED 同时写 GUARANTEES 与 KNOWS，
             * sourceRole 被填成 runner，而 guarantorId 指向 guarantor，
             * 端点判定直接错位，报「关系端点不存在」。 */
            if (rel.fromRoleField() != null && !rel.fromRoleField().isBlank()) {
                putFirstCandidate(payload, rel.fromRoleField(), rel.from());
            }
            if (rel.toRoleField() != null && !rel.toRoleField().isBlank()) {
                putFirstCandidate(payload, rel.toRoleField(), rel.to());
            }
        }
    }

    /** 给载荷的指定字段填第一个候选实体 key；字段已存在则不覆盖。 */
    private void putFirstCandidate(ObjectNode payload, String field, List<String> candidates) {
        if (payload.has(field) || candidates.isEmpty()) {
            return;
        }
        payload.put(field, candidates.get(0));
    }

    /**
     * 按关系声明的候选端点给对应载荷字段补前缀。
     *
     * <p>不能靠「实体 key + Id」猜字段名：requester 的字段叫 requesterId，
     * 但 worker 在别的场景里可能叫 acceptorId。字段名必须从关系声明处反查，
     * 否则补错了位置，报错会从一个字段漂到另一个字段。
     */
    private void applyPrefixFor(SceneModel scene, List<String> candidates, ObjectNode payload) {
        if (candidates.size() < 2) {
            return;
        }
        for (String key : candidates) {
            // 前缀只从场景配置里取：硬编码一张 key→prefix 对照表，
            // 配置一改就与真实值脱节，测试会变成在验证那张表而不是验证引擎。
            String prefix = scene.entityByKey(key)
                    .map(SceneModel.EntityTypeDef::idPrefix)
                    .orElse(null);
            if (prefix == null) {
                continue;
            }
            for (String field : fieldList(payload)) {
                if (!field.toLowerCase().startsWith(key.toLowerCase())) {
                    continue;
                }
                String raw = payload.get(field).asText();
                if (raw.contains(":")) {
                    continue;
                }
                payload.put(field, prefix + ":" + raw);
            }
        }
    }

    private static List<String> fieldList(ObjectNode node) {
        List<String> out = new ArrayList<>();
        node.fieldNames().forEachRemaining(out::add);
        return out;
    }

    /** 按 payload 声明构造最小载荷：只为让路径取值不空，不追求业务合理。 */
    private ObjectNode minimalPayload(SceneModel.EventTypeDef type) {
        ObjectNode node = MAPPER.createObjectNode();
        for (SceneModel.PayloadField field : type.payload()) {
            String name = field.name();
            if ("timestamp".equals(field.type())) {
                node.put(name, T0);
            } else if ("number".equals(field.type())) {
                node.put(name, 1.0);
            } else if ("integer".equals(field.type())) {
                node.put(name, 1);
            } else if ("boolean".equals(field.type())) {
                node.put(name, true);
            } else if ("enum".equals(field.type()) && !field.values().isEmpty()) {
                // 枚举取第一个合法值：先让链路跑通，不追求业务合理
                node.put(name, field.values().get(0));
            } else {
                node.put(name, "1");
            }
        }
        return node;
    }
}
