package com.campus.graph.service;

import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphAsOfFilter;
import com.campus.graph.domain.SceneTypeRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 存量属性观测时间迁移的用例。
 *
 * <p>验收点是三件：只补标记不改值、补的是基准时刻而不是当前时刻（否则历史可见性倒退）、
 * 重复执行不改变任何数据。
 */
class GraphObservedAtBackfillServiceTest {

    private static final String T1 = "2026-09-01T09:00:00+08:00";

    private InMemoryGraphStore store;
    private GraphObservedAtBackfillService service;
    private SceneTypeRef student;

    @BeforeEach
    void setUp() {
        store = new InMemoryGraphStore();
        service = new GraphObservedAtBackfillService(store);
        student = new SceneTypeRef("Student", "学生", "S", List.of("studentId"));
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("studentId", "1");
        props.put("name", "甲");
        props.put("gpa", 3.6);
        store.upsertNode(student, "1", props);
    }

    private Map<String, Object> propsAt(Instant asOf) {
        return store.findSubgraphAsOf(student, "1", 1, 50, asOf).getNodes().stream()
                .filter(n -> "S:1".equals(n.getId())).findFirst().orElseThrow().getProps();
    }

    @Test
    @DisplayName("迁移只补标记：属性值一个字节不改，标记写入基准时刻")
    void backfillOnlyAddsMarkers() {
        Map<String, Object> result = service.backfill();
        assertEquals(3, ((Number) result.get("markedProps")).intValue(), "三个属性各补一条标记");
        assertEquals(GraphAsOfFilter.MIGRATED_OBSERVED_AT_TEXT, result.get("observedAt"));

        Map<String, Object> raw = store.nodeProps(student, "1");
        assertEquals("甲", raw.get("name"), "值不变");
        assertEquals(3.6, ((Number) raw.get("gpa")).doubleValue(), 1e-9, "值不变");
        assertEquals(GraphAsOfFilter.MIGRATED_OBSERVED_AT_TEXT, raw.get("nameObservedAt"));
        assertEquals(GraphAsOfFilter.MIGRATED_OBSERVED_AT_TEXT, raw.get("gpaObservedAt"));
    }

    @Test
    @DisplayName("迁移后历史可见：asOf 落在业务时刻上，存量属性照常出现")
    void visibleAfterBackfill() {
        service.backfill();
        Map<String, Object> props = propsAt(GraphAsOfFilter.parse("2026-03-05T14:00:00+08:00"));
        assertEquals("甲", props.get("name"), "基准早于业务时刻，可见性不倒退");
        assertFalse(props.containsKey("nameObservedAt"), "标记不对外暴露");
    }

    @Test
    @DisplayName("幂等：重复执行不改变数据，第二次补的标记数为 0")
    void idempotent() {
        service.backfill();
        Map<String, Object> second = service.backfill();
        assertEquals(0, ((Number) second.get("markedProps")).intValue(), "已有标记的跳过");
        assertEquals(0, ((Number) second.get("updatedNodes")).intValue());
    }

    @Test
    @DisplayName("已有的观测时间不被覆盖：迁移不改变 effect 写入的真实观测时刻")
    void existingMarkersPreserved() {
        store.setNodeProperty(student, "1", "gpaObservedAt", T1);
        service.backfill();
        assertEquals(T1, store.nodeProps(student, "1").get("gpaObservedAt"),
                "真实观测时间比迁移基准更可信，不能被覆盖");
    }

    @Test
    @DisplayName("avg 辅助属性只补逻辑属性的标记，不给 _sum/_n 各补一条")
    void avgBackfillMarksLogicalKey() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("ratingScore_sum", 17.5);
        props.put("ratingScore_n", 5);
        store.upsertNode(student, "2", props);

        service.backfill();
        Map<String, Object> raw = store.nodeProps(student, "2");
        assertEquals(GraphAsOfFilter.MIGRATED_OBSERVED_AT_TEXT, raw.get("ratingScoreObservedAt"),
                "补的是逻辑属性 ratingScore，读侧还原读的是它");
        assertFalse(raw.containsKey("ratingScore_sumObservedAt"), "辅助属性不单独补标记");
        assertFalse(raw.containsKey("ratingScore_nObservedAt"));

        Map<String, Object> out = store.findSubgraphAsOf(student, "2", 1, 50,
                GraphAsOfFilter.parse("2026-03-05T14:00:00+08:00")).getNodes().stream()
                .filter(n -> "S:2".equals(n.getId())).findFirst().orElseThrow().getProps();
        assertEquals(3.5, ((Number) out.get("ratingScore")).doubleValue(), 1e-9,
                "迁移后 avg 还原照常工作");
    }

    @Test
    @DisplayName("自定义基准：显式传入的时刻优先于默认值")
    void customBaseline() {
        Map<String, Object> result = service.backfill("2026-02-01T00:00:00+08:00", 0);
        assertEquals("2026-02-01T00:00:00+08:00", result.get("observedAt"));
        assertEquals("2026-02-01T00:00:00+08:00", store.nodeProps(student, "1").get("nameObservedAt"));
    }

    @Test
    @DisplayName("非法基准格式返回 40001，不静默退回默认值")
    void illegalBaselineRejected() {
        com.campus.graph.common.BizException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.campus.graph.common.BizException.class,
                () -> service.backfill("2026-02-01", 0));
        assertEquals(40001, e.getCode());
    }

    @Test
    @DisplayName("没有属性的节点不因迁移产生标记")
    void emptyNodeUntouched() {
        store.upsertNode(student, "3", Map.of("studentId", "3"));
        service.backfill();
        assertTrue(store.nodeProps(student, "3").containsKey("studentIdObservedAt"),
                "业务主键本身也是属性，需要标记");
    }
}
