package com.campus.graph;

import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.common.BizException;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphAsOfFilter;
import com.campus.graph.domain.GraphEffectBatch;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.GraphView;
import com.campus.graph.domain.RelationTypeRef;
import com.campus.graph.domain.SceneRelationTypeRef;
import com.campus.graph.domain.SceneTypeRef;
import com.campus.graph.dto.GraphQueryRequest;
import com.campus.graph.dto.MatchItemVO;
import com.campus.graph.dto.MatchResponseVO;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.match.MatchWeights;
import com.campus.graph.service.BilateralMatchService;
import com.campus.graph.service.G6Formatter;
import com.campus.graph.service.GraphQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * docs/第三轮测试骨架.md 的 15 项用例逐条转为可执行断言的映射类（t8 门禁预热产物）。
 *
 * <p>骨架写于 S1 设计阶段，当时 S2/S3 尚未落盘；t1/t2 的实现测试用了各自的编号
 * （M-01~M-14 与方法名）。本类保留骨架的 ASOF-01~07 / MATCH-01~08 编号，让门禁报告
 * 能逐条引用骨架条目核对，而不是再发明一套编号。
 *
 * <p>骨架是设计草案，个别口径在落盘时按设计文档细化，差异记在各用例注释里；断言一律
 * 按落盘实现的真实口径写，避免"测试通过但测的是旧草案"。
 */
class Round3SkeletonMappingTest {

    private static final String T0 = "2026-09-01T08:00:00+08:00";
    private static final String T1 = "2026-09-01T09:00:00+08:00";
    private static final String T2 = "2026-09-01T10:00:00+08:00";
    private static final String T3 = "2026-09-01T11:00:00+08:00";

    /** 仓库里的配置根目录：mvn 从 services/graph-service 跑，配置在仓库根的 config/engine。 */
    private static Path engineRoot() {
        for (String candidate : List.of("config/engine", "../config/engine", "../../config/engine")) {
            Path path = Path.of(candidate);
            if (Files.isRegularFile(path.resolve("scene.schema.json"))) {
                return path.toAbsolutePath();
            }
        }
        throw new IllegalStateException("找不到 config/engine，无法加载 service-dispatch 场景");
    }

    /** 只实现 findSubgraph，用于验证 findSubgraphAsOf 的默认委托语义。 */
    private static GraphStore currentSnapshotStore(GraphView snapshot) {
        return new GraphStore() {
            @Override
            public boolean upsertNode(GraphTypeRef type, String nodeId, Map<String, Object> props) {
                return false;
            }
            @Override
            public boolean deleteNode(GraphTypeRef type, String nodeId) {
                return false;
            }
            @Override
            public boolean upsertEdge(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                                      String toId, Map<String, Object> props) {
                return false;
            }
            @Override
            public int deleteEdges(GraphTypeRef fromType, String fromId, RelationTypeRef rel) {
                return 0;
            }
            @Override
            public GraphView findSubgraph(GraphTypeRef centerType, String centerId, int depth, int limit) {
                return snapshot;
            }
            @Override
            public Map<String, Object> nodeProps(GraphTypeRef type, String nodeId) {
                return Map.of();
            }
            @Override
            public int applyBatch(GraphEffectBatch batch) {
                return 0;
            }
            @Override
            public boolean nodeExists(GraphTypeRef type, String nodeId) {
                return false;
            }
            @Override
            public GraphSnapshot loadSnapshot(List<String> nodeTypes, List<String> edgeTypes, int maxNodes) {
                return null;
            }
            @Override
            public Map<String, Long> counts() {
                return Map.of();
            }
            @Override
            public boolean ping() {
                return true;
            }
            @Override
            public String storeType() {
                return "stub";
            }
        };
    }

    @Nested
    @DisplayName("asOf 图查询 ASOF-01~07")
    class AsOfCases {

        private InMemoryGraphStore store;
        private GraphQueryService service;
        private SceneTypeRef student;
        private SceneTypeRef club;
        private SceneRelationTypeRef joins;

        @BeforeEach
        void setUp() {
            store = new InMemoryGraphStore();
            service = new GraphQueryService(store, new G6Formatter(), new GraphProperties());
            student = new SceneTypeRef("Student", "学生", "S", List.of("studentId"));
            club = new SceneTypeRef("Club", "社团", "B", List.of("clubId"));
            joins = new SceneRelationTypeRef("JOINS", "加入", List.of("Student"), List.of("Club"), club);
            store.upsertNode(student, "1", Map.of("studentId", "1", "name", "甲"));
            store.upsertNode(club, "9", Map.of("clubId", "9", "name", "摄影社"));
        }

        private GraphQueryRequest req(String asOf) {
            GraphQueryRequest req = new GraphQueryRequest();
            req.setCenterType("Student");
            req.setCenterId("1");
            req.setAsOf(asOf);
            return req;
        }

        @Test
        @DisplayName("ASOF-01 未覆盖 asOf 的实现默认委托当前快照")
        void defaultDelegatesToCurrentSnapshot() {
            GraphView snapshot = new GraphView();
            snapshot.getStats().put("marker", "current");
            GraphStore minimal = currentSnapshotStore(snapshot);
            GraphView got = minimal.findSubgraphAsOf(student, "1", 1, 50,
                    GraphAsOfFilter.parse(T1));
            assertSame(snapshot, got, "默认实现不得自己造视图，直接返回 findSubgraph 的结果");
            assertEquals("current", got.getStats().get("marker"));
        }

        @Test
        @DisplayName("ASOF-02 签名不变：findSubgraph 四处参数不含 asOf，新方法单独带 Instant")
        void signaturesUnchanged() throws Exception {
            Method old = GraphStore.class.getMethod("findSubgraph", GraphTypeRef.class,
                    String.class, int.class, int.class);
            assertEquals(4, old.getParameterCount());
            assertFalse(Arrays.stream(old.getParameterTypes()).anyMatch(p -> p == Instant.class),
                    "原调用点不得因为 asOf 而改签名");
            Method asOfMethod = GraphStore.class.getMethod("findSubgraphAsOf", GraphTypeRef.class,
                    String.class, int.class, int.class, Instant.class);
            assertEquals(5, asOfMethod.getParameterCount());
            assertEquals(Instant.class, asOfMethod.getParameterTypes()[4]);
        }

        @Test
        @DisplayName("ASOF-03 左闭右开：建立时刻与区间内可见，关闭时刻不可见")
        void halfOpenWindow() {
            store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
            store.closeEdge(student, "1", joins, "9", T2);
            assertEquals(1, service.queryAsOf(req(T1)).getEdges().size(), "validFrom 落在 asOf 上闭合");
            assertEquals(1, service.queryAsOf(req("2026-09-01T09:30:00+08:00")).getEdges().size());
            assertEquals(0, service.queryAsOf(req(T2)).getEdges().size(), "validTo 落在 asOf 上开区间");
        }

        @Test
        @DisplayName("ASOF-04 多段历史：asOf 落在各段区间只取当时有效段")
        void multiSegmentHistory() {
            store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T0);
            store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T2);
            store.closeEdge(student, "1", joins, "9", T3);
            assertEquals(0, service.queryAsOf(req("2026-09-01T07:00:00+08:00")).getEdges().size());
            assertEquals(1, service.queryAsOf(req(T1)).getEdges().size(), "第一段");
            assertEquals(2, service.queryAsOf(req(T2)).getEdges().size(), "两段都有效");
            assertEquals(1, service.queryAsOf(req(T3)).getEdges().size(), "较晚段关闭，较早段仍开");
        }

        @Test
        @DisplayName("ASOF-05 关闭边不删边：当前视图仍可见，关闭后的 asOf 查不到")
        void closedEdgeNotDeleted() {
            store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
            store.closeEdge(student, "1", joins, "9", T2);
            assertEquals(1, service.query(req(null)).getEdges().size(), "关边不删边");
            assertEquals(1, service.queryAsOf(req(T1)).getEdges().size());
            assertEquals(0, service.queryAsOf(req(T3)).getEdges().size());
        }

        @Test
        @DisplayName("ASOF-06 未来时刻：未建立边不可见；骨架初稿写'空子图'按设计 §1.2 细化为两类")
        void futureInstant() {
            store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
            assertEquals(0, service.queryAsOf(req(T0)).getEdges().size(), "早于 validFrom 确实是空");
            assertEquals(1, service.queryAsOf(req("2030-01-01T00:00:00+08:00")).getEdges().size(),
                    "未关闭的边在未来仍有效，不能一律回落空");
        }

        @Test
        @DisplayName("ASOF-07 非法时间格式：抛业务码 40001，不静默当当前时刻")
        void illegalFormatRejected() {
            store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
            for (String bad : List.of("2026-09-01", "昨天", "2026-09-01T09:00:00")) {
                BizException e = assertThrows(BizException.class,
                        () -> service.queryAsOf(req(bad)), "应拒收：" + bad);
                assertEquals(40001, e.getCode(), "格式错误走业务码，不是 500 也不是静默降级");
            }
        }
    }

    @Nested
    @DisplayName("供需双边匹配 MATCH-01~08")
    class MatchCases {

        private InMemoryGraphStore store;
        private BilateralMatchService service;
        private GraphTypeCatalog catalog;
        private GraphTypeRef taskType;
        private GraphTypeRef workerType;
        private GraphTypeRef skillType;
        private GraphTypeRef areaType;

        @BeforeEach
        void setUp() {
            GraphSceneTypes sceneTypes = new GraphSceneTypes(engineRoot().toString(), "service-dispatch");
            sceneTypes.init();
            catalog = sceneTypes.catalog();
            store = new InMemoryGraphStore();
            store.setCatalog(catalog);
            service = new BilateralMatchService(store, sceneTypes, new GraphProperties());
            taskType = catalog.byLabel("Task").orElseThrow();
            workerType = catalog.byLabel("Worker").orElseThrow();
            skillType = catalog.byLabel("Skill").orElseThrow();
            areaType = catalog.byLabel("Area").orElseThrow();
        }

        private void base() {
            skill("1"); skill("2"); skill("3");
            area("1", 116.4012, 39.9099);
            area("2", 117.0, 39.9099);
            task("1", "周末搬家", 50, 3, 116.4012, 39.9099);
            requires("1", "1"); requires("1", "2"); requires("1", "3");
            locatedAt("1", "1");
        }
        private void skill(String id) {
            store.upsertNode(skillType, id, Map.of("name", "技能" + id));
        }
        private void area(String id, Double lng, Double lat) {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("name", "区域" + id);
            if (lng != null && lat != null) {
                props.put("centerLng", lng);
                props.put("centerLat", lat);
            }
            store.upsertNode(areaType, id, props);
        }
        private void task(String id, String name, int budget, int urge, Double lng, Double lat) {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("name", name);
            if (budget >= 0) props.put("budget", budget);
            if (urge >= 0) props.put("urgeLevel", urge);
            if (lng != null && lat != null) {
                props.put("lng", lng);
                props.put("lat", lat);
            }
            store.upsertNode(taskType, id, props);
        }
        private void worker(String id, String name, int reliability) {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("name", name);
            if (reliability >= 0) props.put("reliabilityScore", reliability);
            store.upsertNode(workerType, id, props);
        }
        private void requires(String taskId, String skillId) {
            store.upsertEdge(taskType, taskId, relation("REQUIRES"), skillId, null);
        }
        private void locatedAt(String taskId, String areaId) {
            store.upsertEdge(taskType, taskId, relation("LOCATED_AT"), areaId, null);
        }
        private void serves(String workerId, String areaId) {
            store.upsertEdge(workerType, workerId, relation("SERVES"), areaId, null);
        }
        private void hasSkill(String workerId, String skillId, int level) {
            store.upsertEdge(workerType, workerId, relation("HAS_SKILL"), skillId, Map.of("level", level));
        }
        private RelationTypeRef relation(String key) {
            return catalog.relation(key).orElseThrow();
        }
        private MatchResponseVO match(String taskId) {
            return service.match(taskId, MatchWeights.MAX_TOP,
                    Instant.parse("2026-11-20T00:00:00Z"));
        }
        private MatchResponseVO match(String taskId, int top) {
            return service.match(taskId, top, Instant.parse("2026-11-20T00:00:00Z"));
        }
        private MatchItemVO item(MatchResponseVO resp, String workerId) {
            return resp.getItems().stream().filter(i -> i.getWorkerId().equals(workerId))
                    .findFirst().orElseThrow(() -> new AssertionError("候选里没有 " + workerId + "：" + ids(resp)));
        }
        private List<String> ids(MatchResponseVO resp) {
            return resp.getItems().stream().map(MatchItemVO::getWorkerId).toList();
        }

        @Test
        @DisplayName("MATCH-01 最终分取两侧较小值，不是加权和")
        void finalScoreIsMinOfBothSides() {
            base();
            worker("3001", "技能命中一项", 100);
            serves("3001", "1");
            hasSkill("3001", "1", 5);
            MatchItemVO it = item(match("1"), "WK:3001");
            double min = Math.min(it.getDemandSideScore(), it.getSupplySideScore());
            double avg = (it.getDemandSideScore() + it.getSupplySideScore()) / 2;
            assertEquals(min, it.getFinalScore(), 1e-9);
            assertTrue(it.getFinalScore() <= avg + 1e-9, "取 min 不得高于两侧均值");
        }

        @Test
        @DisplayName("MATCH-02 单侧极低分不被另一侧掩盖")
        void singleLowSideNotMasked() {
            base();
            task("1", "远单低价", 0, 0, 116.4012, 39.9099);
            worker("3002", "技能全中但够不着", 100);
            serves("3002", "2");
            hasSkill("3002", "1", 5); hasSkill("3002", "2", 5); hasSkill("3002", "3", 5);
            MatchItemVO it = item(match("1"), "WK:3002");
            assertEquals(MatchWeights.SUPPLY_LOAD, it.getSupplySideScore(), 1e-4,
                    "收入与紧急度归零后供给侧只剩负载因子");
            assertEquals(it.getSupplySideScore(), it.getFinalScore(), 1e-4);
            assertTrue(it.getDemandSideScore() > it.getFinalScore(), "低供给不能被高需求抬成分数居中");
        }

        @Test
        @DisplayName("MATCH-03 两侧都高才得高分")
        void bothHighYieldsHighScore() {
            base();
            task("1", "高薪急单", 50, 3, 116.4012, 39.9099);
            worker("3003", "双侧都优", 100);
            serves("3003", "1");
            hasSkill("3003", "1", 5); hasSkill("3003", "2", 5); hasSkill("3003", "3", 5);
            MatchItemVO it = item(match("1"), "WK:3003");
            assertEquals(1.0, it.getDemandSideScore(), 1e-4);
            assertEquals(1.0, it.getSupplySideScore(), 1e-4);
            assertEquals(1.0, it.getFinalScore(), 1e-4);
        }

        @Test
        @DisplayName("MATCH-04 技能与区域都不命中才不入候选（骨架初稿只写技能不匹配）")
        void mismatchedSkillAndAreaExcluded() {
            base();
            skill("9");
            area("3", 116.5, 39.9);
            worker("3099", "不对口", 100);
            hasSkill("3099", "9", 5);
            serves("3099", "3");
            assertFalse(ids(match("1")).contains("WK:3099"),
                    "落盘实现按设计 §2 取技能/区域两路并集：只有两路都不命中才排除");
        }

        @Test
        @DisplayName("MATCH-05 技能经二跳 task-REQUIRES→skill←HAS_SKILL-worker 可达")
        void skillMatchTwoHopReachable() {
            base();
            worker("3005", "技能全中", 100);
            hasSkill("3005", "1", 5); hasSkill("3005", "2", 5); hasSkill("3005", "3", 5);
            MatchItemVO it = item(match("1"), "WK:3005");
            assertEquals("技能匹配 3/3", it.getReasons().get(0));
        }

        @Test
        @DisplayName("MATCH-06 区域匹配：worker SERVES 任务所在区域时分高")
        void areaMatch() {
            base();
            worker("3006", "就在片区", 100);
            serves("3006", "1");
            MatchItemVO it = item(match("1"), "WK:3006");
            assertTrue(it.getReasons().contains("服务区域重合"), it.getReasons().toString());
            assertEquals(MatchWeights.SUPPLY_AREA + MatchWeights.SUPPLY_INCOME
                    + MatchWeights.SUPPLY_URGENCY + MatchWeights.SUPPLY_LOAD,
                    it.getSupplySideScore(), 1e-4);
        }

        @Test
        @DisplayName("MATCH-07 确定性：同一任务重复调用顺序与分值完全一致")
        void deterministic() {
            base();
            for (String id : List.of("3002", "3001")) {
                worker(id, "同分" + id, 100);
                serves(id, "1");
                hasSkill(id, "1", 5);
            }
            MatchResponseVO first = match("1");
            MatchResponseVO second = match("1");
            assertEquals(List.of("WK:3001", "WK:3002"), ids(first), "同分按 workerId 升序稳定");
            assertEquals(ids(first), ids(second));
            assertEquals(first.getItems().get(0).getFinalScore(), second.getItems().get(0).getFinalScore(), 1e-9);
        }

        @Test
        @DisplayName("MATCH-08 过滤与分页：先全排再截断，偏移正确不重复不漏")
        void filterAndPaging() {
            base();
            worker("3001", "低分", 100);
            serves("3001", "1");
            worker("3002", "高分", 100);
            serves("3002", "1");
            hasSkill("3002", "1", 5); hasSkill("3002", "2", 5); hasSkill("3002", "3", 5);
            worker("3003", "中分", 100);
            serves("3003", "1");
            hasSkill("3003", "1", 5);
            MatchResponseVO resp = match("1", 2);
            assertEquals(2, resp.getItems().size());
            assertEquals(List.of("WK:3002", "WK:3003"), ids(resp), "不能按 id 先截断漏掉高分");
            assertNotNull(resp.getScorer());
            assertEquals(taskType.globalId("1"), resp.getTaskId(),
                    "图内 id 必须按场景配置的 idPrefix 派生，不照抄契约示例里的 T:");
        }
    }
}
