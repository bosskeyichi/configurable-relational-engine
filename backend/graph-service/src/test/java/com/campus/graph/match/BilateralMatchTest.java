package com.campus.graph.match;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.RelationTypeRef;
import com.campus.graph.dto.MatchItemVO;
import com.campus.graph.dto.MatchResponseVO;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.service.BilateralMatchService;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 供需双边匹配测试，对应用例编号 M-01 ~ M-14（docs/第三轮asOf与双边匹配设计.md §4.3）。
 *
 * <p>数据全部用 service-dispatch 真实场景配置的类型目录构造：匹配实现读的是配置里的标签与
 * 前缀，用枚举造数据会绕开这条链路，测出来的东西和线上不是一回事。
 *
 * <p>断言尽量直接绑 {@link MatchWeights} 的常量而不是写死小数：改权重时公式类断言仍然成立，
 * 数值类断言会跟着一起偏，能立刻暴露出"权重改了但测试没改"。
 */
class BilateralMatchTest {

    /** 时间窗用例的固定判定时刻：避免用当前时间导致"过几个月跑就失效"。 */
    private static final Instant AT = Instant.parse("2026-11-20T00:00:00Z");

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

    // ---------------------------------------------------------------- 造数据

    /** 标准骨架：三个技能、任务在 AR:1，AR:1 有中心点，AR:2 在 50 公里外。 */
    private void base() {
        skill("1");
        skill("2");
        skill("3");
        area("1", 116.4012, 39.9099);
        area("2", 117.0, 39.9099);
        task("1", "周末搬家", 50, 3, 116.4012, 39.9099);
        requires("1", "1");
        requires("1", "2");
        requires("1", "3");
        locatedAt("1", "1");
    }

    private void skill(String id) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("name", "技能" + id);
        store.upsertNode(skillType, id, props);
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

    private void task(String id, String name, double budget, int urge, Double lng, Double lat) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("name", name);
        if (budget >= 0) {
            props.put("budget", budget);
        }
        if (urge >= 0) {
            props.put("urgeLevel", urge);
        }
        if (lng != null && lat != null) {
            props.put("lng", lng);
            props.put("lat", lat);
        }
        store.upsertNode(taskType, id, props);
    }

    private void worker(String id, String name, double reliability) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("name", name);
        if (reliability >= 0) {
            props.put("reliabilityScore", reliability);
        }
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

    /** 服务关系带时间窗：validFrom 必填，关闭要走 closeEdge 才留得下历史。 */
    private void servesAt(String workerId, String areaId, String validFrom, String validTo) {
        store.upsertEdgeVersioned(workerType, workerId, relation("SERVES"), areaId, null, validFrom);
        if (validTo != null) {
            store.closeEdge(workerType, workerId, relation("SERVES"), areaId, validTo);
        }
    }

    private void hasSkill(String workerId, String skillId, int level) {
        store.upsertEdge(workerType, workerId, relation("HAS_SKILL"), skillId, Map.of("level", level));
    }

    private void accepts(String workerId, String taskId) {
        store.upsertEdge(workerType, workerId, relation("ACCEPTS"), taskId, null);
    }

    private RelationTypeRef relation(String key) {
        return catalog.relation(key).orElseThrow();
    }

    // ---------------------------------------------------------------- 取结果

    private MatchResponseVO match(String taskId) {
        return service.match(taskId, MatchWeights.MAX_TOP, AT);
    }

    private MatchItemVO item(MatchResponseVO resp, String workerId) {
        return resp.getItems().stream()
                .filter(i -> i.getWorkerId().equals(workerId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("候选里没有 " + workerId + "，实际：" + ids(resp)));
    }

    private List<String> ids(MatchResponseVO resp) {
        return resp.getItems().stream().map(MatchItemVO::getWorkerId).toList();
    }

    private double kmTo(double lng, double lat) {
        return BilateralMatchService.haversineKm(new BilateralMatchService.Point(116.4012, 39.9099),
                new BilateralMatchService.Point(lng, lat));
    }

    // ---------------------------------------------------------------- M-01 ~ M-14

    @Test
    @DisplayName("M-01 技能全命中：覆盖因子为 1.0")
    void fullSkillCoverage() {
        base();
        worker("3001", "全命中", 100);
        serves("3001", "1");
        hasSkill("3001", "1", 5);
        hasSkill("3001", "2", 5);
        hasSkill("3001", "3", 5);
        worker("3002", "只命中一技", 100);
        serves("3002", "1");
        hasSkill("3002", "1", 5);

        MatchResponseVO resp = match("1");
        assertEquals("技能匹配 3/3", item(resp, "WK:3001").getReasons().get(0));
        assertEquals("技能匹配 1/3", item(resp, "WK:3002").getReasons().get(0));
        // 两个候选只差技能覆盖：分差 = 0.40 ×（3/3 - 1/3）
        double diff = item(resp, "WK:3001").getDemandSideScore() - item(resp, "WK:3002").getDemandSideScore();
        assertEquals(MatchWeights.DEMAND_SKILL_COVERAGE * (2.0 / 3.0), diff, 1e-3);
    }

    @Test
    @DisplayName("M-02 技能全不命中但区域重合：仍进候选集，需求侧分靠距离与信誉撑住")
    void areaOnlyCandidateStillListed() {
        base();
        worker("3002", "不对口但在片区", 100);
        serves("3002", "1");

        MatchResponseVO resp = match("1");
        MatchItemVO only = item(resp, "WK:3002");
        assertEquals("技能匹配 0/3", only.getReasons().get(0));
        // 覆盖 0、等级缺等级记录取中性、距离 0km 满分、信誉 100 满分
        double expected = MatchWeights.DEMAND_SKILL_LEVEL * MatchWeights.NEUTRAL
                + MatchWeights.DEMAND_DISTANCE * 1.0
                + MatchWeights.DEMAND_RELIABILITY * 1.0;
        assertEquals(expected, only.getDemandSideScore(), 1e-4);
    }

    @Test
    @DisplayName("M-03 SERVES 已关闭：不再参与匹配")
    void closedServesExcluded() {
        base();
        worker("3003", "上月服务过", 100);
        servesAt("3003", "1", "2026-01-01T00:00:00+08:00", "2026-02-01T00:00:00+08:00");
        hasSkill("3003", "1", 5);

        assertFalse(ids(match("1")).contains("WK:3003"), "SERVES 已关的接单者不该再进候选");
    }

    @Test
    @DisplayName("M-04 手上有进行中订单：不再推荐")
    void busyWorkerExcluded() {
        base();
        task("2", "另一单", 30, 1, 116.4012, 39.9099);
        worker("3004", "手上有一单", 100);
        serves("3004", "1");
        hasSkill("3004", "1", 5);
        accepts("3004", "2");

        assertFalse(ids(match("1")).contains("WK:3004"), "ACCEPTS 有未关闭段的接单者不该再进候选");
    }

    @Test
    @DisplayName("M-05 距离超过 10 公里：距离因子为 0")
    void farAwayDistanceFactorIsZero() {
        base();
        worker("3005", "五十公里外", 100);
        serves("3005", "2");
        hasSkill("3005", "1", 5);

        MatchItemVO only = item(match("1"), "WK:3005");
        double distance = kmTo(117.0, 39.9099);
        assertTrue(distance > MatchWeights.MAX_DISTANCE_KM, "样本距离应超过上限，实际 " + distance);
        assertTrue(only.getReasons().stream().anyMatch(r -> r.equals("距任务 " + String.format(java.util.Locale.ROOT, "%.2f", distance) + "km")),
                "理由必须回填实际距离：" + only.getReasons());
        // 覆盖 1/3、等级满分、距离归零、信誉满分
        double expected = MatchWeights.DEMAND_SKILL_COVERAGE / 3.0
                + MatchWeights.DEMAND_SKILL_LEVEL * 1.0
                + MatchWeights.DEMAND_DISTANCE * 0.0
                + MatchWeights.DEMAND_RELIABILITY * 1.0;
        assertEquals(expected, only.getDemandSideScore(), 1e-4);
    }

    @Test
    @DisplayName("M-06 reliabilityScore 超 100：先裁剪到 1.0 再乘权重")
    void reliabilityClippedBeforeWeighting() {
        base();
        worker("3006", "可靠度爆表", 250);
        serves("3006", "1");

        MatchItemVO only = item(match("1"), "WK:3006");
        // 该候选只靠区域重合进候选集：技能覆盖 0、无等级记录取中性、距离 0、可靠度裁剪到 1.0。
        // 不做裁剪时 0.15 × 2.5 会多出 0.225 的溢价，总分从 0.5 被抬到 0.725，这里就判不过
        double expected = MatchWeights.DEMAND_SKILL_LEVEL * MatchWeights.NEUTRAL
                + MatchWeights.DEMAND_DISTANCE * 1.0
                + MatchWeights.DEMAND_RELIABILITY * 1.0;
        assertEquals(expected, only.getDemandSideScore(), 1e-4);
        assertTrue(only.getDemandSideScore() < 1.0, "可靠度超 100 不能把该侧顶满");
    }

    @Test
    @DisplayName("M-07 两侧都高：finalScore 取较小一侧")
    void bothSidesHighTakesMin() {
        base();
        task("1", "周末搬家", 20, 3, 116.4012, 39.9099);
        worker("3007", "两边都行", 100);
        serves("3007", "1");
        hasSkill("3007", "1", 5);
        hasSkill("3007", "2", 5);
        hasSkill("3007", "3", 5);

        MatchItemVO only = item(match("1"), "WK:3007");
        assertEquals(1.0, only.getDemandSideScore(), 1e-4);
        // 需求侧满分，供给侧被预算 20 元（收入因子 0.4）压到 0.82
        assertEquals(MatchWeights.SUPPLY_AREA + MatchWeights.SUPPLY_INCOME * 0.4
                + MatchWeights.SUPPLY_URGENCY + MatchWeights.SUPPLY_LOAD, only.getSupplySideScore(), 1e-4);
        assertEquals(only.getSupplySideScore(), only.getFinalScore(), 1e-4);
    }

    @Test
    @DisplayName("M-08 需求侧高、供给侧低：finalScore 落到 0.2，不被加权和抬高")
    void minIsNotWeightedSum() {
        base();
        task("1", "远单低价", 0, 0, 116.4012, 39.9099);
        worker("3008", "技能全中但够不着", 100);
        serves("3008", "2");
        hasSkill("3008", "1", 5);
        hasSkill("3008", "2", 5);
        hasSkill("3008", "3", 5);

        MatchItemVO only = item(match("1"), "WK:3008");
        assertEquals(0.75, only.getDemandSideScore(), 1e-4);
        // 负载因子在"已接单排除"之后恒为满分，所以供给侧下界是 0.20
        assertEquals(MatchWeights.SUPPLY_LOAD, only.getSupplySideScore(), 1e-4);
        assertEquals(MatchWeights.SUPPLY_LOAD, only.getFinalScore(), 1e-4);
        double weighted = (only.getDemandSideScore() + only.getSupplySideScore()) / 2;
        assertTrue(only.getFinalScore() < weighted, "取最小值必须低于两侧均值 " + weighted);
    }

    @Test
    @DisplayName("M-09 缺区域坐标：区域可达因子取 0.5 中性值，不记 0")
    void missingAreaCoordinatesUseNeutral() {
        base();
        area("3", null, null);
        worker("3009", "服务区没坐标", 100);
        serves("3009", "3");
        hasSkill("3009", "1", 5);
        hasSkill("3009", "2", 5);
        hasSkill("3009", "3", 5);

        MatchItemVO only = item(match("1"), "WK:3009");
        assertTrue(only.getReasons().contains("缺少区域坐标，可达因子取中性值"), only.getReasons().toString());
        assertEquals(MatchWeights.SUPPLY_AREA * MatchWeights.NEUTRAL + MatchWeights.SUPPLY_INCOME
                + MatchWeights.SUPPLY_URGENCY + MatchWeights.SUPPLY_LOAD, only.getSupplySideScore(), 1e-4);
        // 距离同样缺坐标，需求侧也取中性值
        assertEquals(MatchWeights.DEMAND_SKILL_COVERAGE + MatchWeights.DEMAND_SKILL_LEVEL
                + MatchWeights.DEMAND_DISTANCE * MatchWeights.NEUTRAL + MatchWeights.DEMAND_RELIABILITY,
                only.getDemandSideScore(), 1e-4);
    }

    @Test
    @DisplayName("M-10 同分两候选：按 workerId 升序稳定")
    void tieBreaksByWorkerId() {
        base();
        worker("3002", "同分乙", 100);
        worker("3001", "同分甲", 100);
        for (String id : List.of("3001", "3002")) {
            serves(id, "1");
            hasSkill(id, "1", 5);
        }

        MatchResponseVO first = match("1");
        MatchResponseVO second = match("1");
        assertEquals(List.of("WK:3001", "WK:3002"), ids(first));
        assertEquals(ids(first), ids(second), "同一份数据重复调用顺序必须一致");
        assertEquals(first.getItems().get(0).getFinalScore(), first.getItems().get(1).getFinalScore(), 1e-9);
    }

    @Test
    @DisplayName("M-11 top 小于候选数：先全排再截断，不是先取前 N 个")
    void truncatesAfterSorting() {
        base();
        // 3001 得分最低、3002 最高、3003 居中；若按 id 先截断只会留下 3001/3002 两个低分候选
        worker("3001", "低分", 100);
        serves("3001", "1");
        worker("3002", "高分", 100);
        serves("3002", "1");
        hasSkill("3002", "1", 5);
        hasSkill("3002", "2", 5);
        hasSkill("3002", "3", 5);
        worker("3003", "中分", 100);
        serves("3003", "1");
        hasSkill("3003", "1", 5);

        MatchResponseVO resp = service.match("1", 2, AT);
        assertEquals(2, resp.getItems().size());
        assertEquals(List.of("WK:3002", "WK:3003"), ids(resp));
    }

    @Test
    @DisplayName("M-12 任务不存在：40002")
    void unknownTaskFails() {
        base();
        BizException e = assertThrows(BizException.class, () -> match("9999"));
        assertEquals(ErrorCode.TARGET_NOT_FOUND.getCode(), e.getCode());
    }

    @Test
    @DisplayName("M-13 图未就绪：60004")
    void emptyGraphFails() {
        BizException e = assertThrows(BizException.class, () -> match("1"));
        assertEquals(ErrorCode.GRAPH_NOT_READY.getCode(), e.getCode());
    }

    @Test
    @DisplayName("M-14 reasons 的数值与因子实际取值一致，不是模板串")
    void reasonsMatchActualFactors() {
        base();
        area("2", 117.0, 39.9099);
        worker("3010", "只命中两技", 100);
        serves("3010", "1");
        hasSkill("3010", "1", 5);
        hasSkill("3010", "2", 5);

        MatchItemVO only = item(match("1"), "WK:3010");
        List<String> reasons = only.getReasons();
        assertEquals("技能匹配 2/3", reasons.get(0));
        assertTrue(reasons.contains("距任务 0.00km"), reasons.toString());
        assertTrue(reasons.contains("服务区域重合"), reasons.toString());
        assertTrue(reasons.contains("当前无进行中订单"), reasons.toString());

        // 用理由里报的因子值反推总分：对不上说明理由与评分各说各话
        double coverage = 2.0 / 3.0;
        double distanceFactor = 1.0 - Math.min(0.0, MatchWeights.MAX_DISTANCE_KM) / MatchWeights.MAX_DISTANCE_KM;
        double expectedDemand = MatchWeights.DEMAND_SKILL_COVERAGE * coverage
                + MatchWeights.DEMAND_SKILL_LEVEL * 1.0
                + MatchWeights.DEMAND_DISTANCE * distanceFactor
                + MatchWeights.DEMAND_RELIABILITY * 1.0;
        assertEquals(expectedDemand, only.getDemandSideScore(), 1e-4);
        assertEquals(Math.min(only.getDemandSideScore(), only.getSupplySideScore()), only.getFinalScore(), 1e-4);
        MatchResponseVO response = match("1");
        assertEquals(MatchWeights.SCORER, response.getScorer());
        // taskId 回显图内全局 id，前缀取自场景配置（service-dispatch 的 task.idPrefix=TK）。
        // 断言从配置派生而不是照抄示例值：换场景时前缀会变，写死 T: 的用例会在换场景后失效。
        assertEquals("TK:1", response.getTaskId());
        assertEquals(taskType.globalId("1"), response.getTaskId());
        assertEquals("周末搬家", response.getTaskName());
        // at=2026-11-20T00:00:00Z 按东八区回显，格式与契约 §4.10 示例一致
        assertEquals("2026-11-20 08:00:00", response.getAsOf());
    }
}
