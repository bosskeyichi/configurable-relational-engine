package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphAsOfFilter;
import com.campus.graph.domain.GraphView;
import com.campus.graph.domain.SceneRelationTypeRef;
import com.campus.graph.domain.SceneTypeRef;
import com.campus.graph.dto.GraphQueryRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
 * {@code GraphQueryService.queryAsOf} 的服务层用例。
 *
 * <p>与 {@code GraphAsOfFilterTest} 的分工：那边验证判定规则本身，这里验证规则
 * 经由服务层传入存储、并如实写回 {@code stats} 的整条链路——规则对了但调用链漏传，
 * 结果一样是错的。
 *
 * <p>用内存实现跑，不依赖 Neo4j。真库对照见设计文档 §4.2 的待联调项。
 */
class GraphAsOfQueryTest {

    private static final String T0 = "2026-09-01T08:00:00+08:00";
    private static final String T1 = "2026-09-01T09:00:00+08:00";
    private static final String T2 = "2026-09-01T10:00:00+08:00";
    private static final String T3 = "2026-09-01T11:00:00+08:00";

    private InMemoryGraphStore store;
    private GraphQueryService service;
    private SceneTypeRef student;
    private SceneTypeRef club;
    private SceneRelationTypeRef joins;

    @BeforeEach
    void setUp() {
        store = new InMemoryGraphStore();
        GraphProperties props = new GraphProperties();
        service = new GraphQueryService(store, new G6Formatter(), props);
        student = new SceneTypeRef("Student", "学生", "S", List.of("studentId"));
        club = new SceneTypeRef("Club", "社团", "B", List.of("clubId"));
        joins = new SceneRelationTypeRef("JOINS", "加入", List.of("Student"), List.of("Club"), club);
        store.upsertNode(student, "1", Map.of("studentId", "1", "name", "甲"));
        store.upsertNode(club, "9", Map.of("clubId", "9", "name", "摄影社"));
    }

    private static Instant at(String text) {
        return GraphAsOfFilter.parse(text);
    }

    private GraphQueryRequest req(String centerType, String centerId, String asOf) {
        GraphQueryRequest req = new GraphQueryRequest();
        req.setCenterType(centerType);
        req.setCenterId(centerId);
        req.setAsOf(asOf);
        return req;
    }

    @Test
    @DisplayName("左闭右开：建立时刻可见，关闭时刻不可见")
    void halfOpenWindow() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
        store.closeEdge(student, "1", joins, "9", T2);

        assertEquals(1, service.queryAsOf(req("Student", "1", T1)).getEdges().size(),
                "validFrom 落在 asOf 上属于左端闭合，可见");
        assertEquals(1, service.queryAsOf(req("Student", "1", "2026-09-01T09:30:00+08:00"))
                .getEdges().size(), "区间内可见");
        assertEquals(0, service.queryAsOf(req("Student", "1", T2)).getEdges().size(),
                "validTo 落在 asOf 上属于右端开区间，不可见");
    }

    @Test
    @DisplayName("多段历史：asOf 落在不同段返回不同结果，段数与写入一致")
    void multiSegmentHistory() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T0);
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T2);
        store.closeEdge(student, "1", joins, "9", T3);

        assertEquals(0, service.queryAsOf(req("Student", "1", "2026-09-01T07:00:00+08:00"))
                .getEdges().size(), "第一段建立前没有边");
        assertEquals(1, service.queryAsOf(req("Student", "1", T1)).getEdges().size(), "只有第一段");
        assertEquals(2, service.queryAsOf(req("Student", "1", T2)).getEdges().size(), "两段都有效");
        assertEquals(1, service.queryAsOf(req("Student", "1", T3)).getEdges().size(),
                "较晚那段已关闭，较早那段仍开");
    }

    @Test
    @DisplayName("关闭边：当前视图仍可见（关边不删边），但关闭时刻之后的 asOf 查不到")
    void closedEdge() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
        store.closeEdge(student, "1", joins, "9", T2);

        assertEquals(1, service.query(req("Student", "1", null)).getEdges().size(),
                "当前视图看得到关闭过的边，历史仍在图里");
        assertEquals(1, service.queryAsOf(req("Student", "1", T1)).getEdges().size());
        assertEquals(0, service.queryAsOf(req("Student", "1", T3)).getEdges().size());
    }

    @Test
    @DisplayName("未来时刻：未关闭的边仍可见，尚未建立的边不可见")
    void futureInstant() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
        assertEquals(0, service.queryAsOf(req("Student", "1", T0)).getEdges().size());
        assertEquals(1, service.queryAsOf(req("Student", "1", "2030-01-01T00:00:00+08:00"))
                .getEdges().size(), "没有 validTo 的边在未来仍然有效");
    }

    @Test
    @DisplayName("stats：带 asOf 写回 asOf 与 asOfApplied，不带时 asOfApplied=false")
    void statsReflectAsOf() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);

        GraphView withAsOf = service.queryAsOf(req("Student", "1", T1));
        assertEquals(true, withAsOf.getStats().get("asOfApplied"), "存储支持时间窗，必须标 true");
        assertNotNull(withAsOf.getStats().get("asOf"), "回显归一化后的时刻，便于前端显示");

        GraphView without = service.query(req("Student", "1", null));
        assertEquals(false, without.getStats().get("asOfApplied"), "不带 asOf 时不假装过滤过");
        assertFalse(without.getStats().containsKey("asOf"), "不带 asOf 时没有可回显的时刻");
    }

    @Test
    @DisplayName("asOf 为空串等价于当前视图，不抛错")
    void blankAsOfFallsBack() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
        GraphView view = service.queryAsOf(req("Student", "1", "  "));
        assertEquals(1, view.getEdges().size());
        assertEquals(false, view.getStats().get("asOfApplied"));
    }

    @Test
    @DisplayName("非法格式返回 40001，不是 500 也不是 400")
    void illegalFormatRejected() {
        for (String bad : List.of("2026-09-01", "昨天", "2026-09-01T09:00:00")) {
            BizException e = assertThrows(BizException.class,
                    () -> service.queryAsOf(req("Student", "1", bad)), "应拒收：" + bad);
            assertEquals(40001, e.getCode(), "格式错误走业务码，与项目内其它参数错误口径一致");
        }
    }

    @Test
    @DisplayName("签名不变：无 asOf 的 query 与 findSubgraph 继续可用，asOf 只加不改")
    void signaturesUnchanged() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
        // 旧调用方式：query(req) 与 store.findSubgraph(...) 都不受影响
        assertEquals(1, service.query(req("Student", "1", null)).getEdges().size());
        assertEquals(1, store.findSubgraph(student, "1", 1, 50).getEdges().size());
        assertEquals(1, store.findSubgraphAsOf(student, "1", 1, 50, at(T1)).getEdges().size());
    }

    @Test
    @DisplayName("depth 约束沿用：asOf 不能绕过性能红线")
    void depthStillEnforced() {
        GraphQueryRequest req = req("Student", "1", T1);
        req.setDepth(3);
        BizException e = assertThrows(BizException.class, () -> service.queryAsOf(req));
        assertEquals(10001, e.getCode(), "带 asOf 也要受 depth≤2 约束");
    }

    @Test
    @DisplayName("limit 收敛：asOf 查询同样收敛到上限并标记 limitClamped")
    void limitStillClamped() {
        GraphQueryRequest req = req("Student", "1", T1);
        req.setLimit(9999);
        GraphView view = service.queryAsOf(req);
        assertEquals(500, ((Number) view.getStats().get("limit")).intValue());
        assertEquals(true, view.getStats().get("limitClamped"));
    }

    @Test
    @DisplayName("中心节点不存在返回 40002，asOf 不影响该判定")
    void missingCenter() {
        BizException e = assertThrows(BizException.class,
                () -> service.queryAsOf(req("Student", "404", T1)));
        assertEquals(40002, e.getCode());
    }

    @Test
    @DisplayName("类型校验查目录：未知类型抛 40001，消息带当前场景可选清单")
    void unknownTypeListsCandidates() {
        BizException e = assertThrows(BizException.class,
                () -> service.queryAsOf(req("Worker", "1", T1)));
        assertEquals(40001, e.getCode());
        assertTrue(e.getMessage().contains("Worker"), e.getMessage());
        assertTrue(e.getMessage().contains("Student"), "消息应给出可选类型：" + e.getMessage());
    }

    @Test
    @DisplayName("存量迁移后可见性：补基准观测时间，asOf 落在业务时刻仍能看到存量属性")
    void migratedLegacyPropsVisible() {
        Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("gpa", 3.6);
        store.upsertNode(student, "1", legacy);
        // 迁移动作：只补标记
        store.setNodeProperty(student, "1", "gpa" + GraphAsOfFilter.OBSERVED_AT_SUFFIX,
                GraphAsOfFilter.MIGRATED_OBSERVED_AT_TEXT);

        Map<String, Object> props = service.queryAsOf(req("Student", "1", "2026-03-05T14:00:00+08:00"))
                .getNodes().stream().filter(n -> "S:1".equals(n.getId())).findFirst().orElseThrow().getProps();
        assertEquals(3.6, ((Number) props.get("gpa")).doubleValue(), 1e-9,
                "迁移基准早于业务时刻，可见性与改造前一致");
        assertFalse(props.containsKey("gpaObservedAt"), "观测标记不外露");
    }
}
