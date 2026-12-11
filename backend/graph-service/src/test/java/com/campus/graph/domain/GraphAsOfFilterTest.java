package com.campus.graph.domain;

import com.campus.graph.dao.InMemoryGraphStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * asOf 时间窗查询测试。
 *
 * <p>断言口径来自 docs/第二轮执行器设计.md §2.4：边按 validFrom/validTo 判定有效，
 * 关边不删边，存量边（无时间窗）始终可见。用内存实现跑，验证
 * "写入时记下的时间窗能被查询正确解释"。
 */
class GraphAsOfFilterTest {

    private static final String T0 = "2026-09-01T08:00:00+08:00";
    private static final String T1 = "2026-09-01T09:00:00+08:00";
    private static final String T2 = "2026-09-01T10:00:00+08:00";
    private static final String T3 = "2026-09-01T11:00:00+08:00";

    private InMemoryGraphStore store;
    private SceneTypeRef student;
    private SceneTypeRef club;
    private SceneRelationTypeRef joins;

    @BeforeEach
    void setUp() {
        store = new InMemoryGraphStore();
        student = new SceneTypeRef("Student", "学生", "S", List.of("studentId"));
        club = new SceneTypeRef("Club", "社团", "B", List.of("clubId"));
        joins = new SceneRelationTypeRef("JOINS", "加入", List.of("Student"), List.of("Club"), club);
        store.upsertNode(student, "1", Map.of("studentId", "1", "name", "甲"));
        store.upsertNode(club, "9", Map.of("clubId", "9", "name", "摄影社"));
    }

    private static Instant at(String text) {
        return GraphAsOfFilter.parse(text);
    }

    @Test
    @DisplayName("时间窗：只在区间内可见，边界按 validFrom<=asOf 且 validTo>asOf")
    void edgeVisibleOnlyInsideWindow() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of("role", "member"), T1);
        store.closeEdge(student, "1", joins, "9", T2);

        assertEquals(0, store.findSubgraphAsOf(student, "1", 1, 50, at(T0)).getEdges().size(),
                "区间之前边还没建立");
        assertEquals(1, store.findSubgraphAsOf(student, "1", 1, 50, at(T1)).getEdges().size(),
                "起点整点 validFrom==asOf 应可见");
        assertEquals(1, store.findSubgraphAsOf(student, "1", 1, 50,
                at("2026-09-01T09:30:00+08:00")).getEdges().size(), "区间内可见");
        assertEquals(0, store.findSubgraphAsOf(student, "1", 1, 50, at(T2)).getEdges().size(),
                "关闭整点边已失效，不该出现");
        assertEquals(0, store.findSubgraphAsOf(student, "1", 1, 50, at(T3)).getEdges().size());
    }

    @Test
    @DisplayName("关边不删边：asOf 落在窗口内时，关闭过的边仍能查到")
    void closedEdgeStillVisibleInWindow() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
        store.closeEdge(student, "1", joins, "9", T2);

        assertEquals(1, store.findSubgraph(student, "1", 1, 50).getEdges().size(),
                "关闭不删边，当前视图仍能看到");
        assertEquals(1, store.findSubgraphAsOf(student, "1", 1, 50, at(T1)).getEdges().size());
    }

    @Test
    @DisplayName("存量边兼容：没有 validFrom/validTo 的边在任何 asOf 下都可见")
    void legacyEdgeAlwaysVisible() {
        store.upsertEdge(student, "1", joins, "9", Map.of("role", "legacy"));

        for (String asOf : List.of("2020-01-01T00:00:00+08:00", T1, "2030-01-01T00:00:00+08:00")) {
            assertEquals(1, store.findSubgraphAsOf(student, "1", 1, 50, at(asOf)).getEdges().size(),
                    "存量边没有时间窗，不应被过滤：" + asOf);
        }
    }

    @Test
    @DisplayName("多段：进入两次、关一次后，较早那段仍开、较晚那段已闭")
    void multipleSegments() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T0);
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T2);
        store.closeEdge(student, "1", joins, "9", T3);

        assertEquals(1, store.findSubgraphAsOf(student, "1", 1, 50, at(T1)).getEdges().size(),
                "T1 只有第一段");
        assertEquals(2, store.findSubgraphAsOf(student, "1", 1, 50, at(T2)).getEdges().size(),
                "T2 两段都有效");
        assertEquals(1, store.findSubgraphAsOf(student, "1", 1, 50, at(T3)).getEdges().size(),
                "T3 关了较晚那段，较早那段仍开");
    }

    @Test
    @DisplayName("属性可见性：observedAt 晚于 asOf 的值不出现，早于则出现")
    void propertyVisibilityByObservedAt() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("gpa", 3.6);
        props.put("gpaObservedAt", T2);
        store.upsertNode(student, "1", props);

        Map<String, Object> early = store.findSubgraphAsOf(student, "1", 1, 50, at(T1))
                .getNodes().stream().filter(n -> "S:1".equals(n.getId())).findFirst().orElseThrow().getProps();
        assertFalse(early.containsKey("gpa"), "写入时间晚于 asOf，当时还没这个值");
        assertFalse(early.containsKey("gpaObservedAt"), "观测时间标记不该对外暴露");

        Map<String, Object> late = store.findSubgraphAsOf(student, "1", 1, 50, at(T3))
                .getNodes().stream().filter(n -> "S:1".equals(n.getId())).findFirst().orElseThrow().getProps();
        assertEquals(3.6, ((Number) late.get("gpa")).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("存量属性兼容：没有 observedAt 的属性在 asOf 下仍可见")
    void legacyPropertyAlwaysVisible() {
        store.upsertNode(student, "1", Map.of("name", "甲"));
        Map<String, Object> props = store.findSubgraphAsOf(student, "1", 1, 50,
                at("2020-01-01T00:00:00+08:00"))
                .getNodes().stream().filter(n -> "S:1".equals(n.getId())).findFirst().orElseThrow().getProps();
        assertEquals("甲", props.get("name"));
    }

    @Test
    @DisplayName("asOf 为空时等价于当前视图")
    void nullAsOfEqualsCurrentView() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
        assertEquals(store.findSubgraph(student, "1", 1, 50).getEdges().size(),
                store.findSubgraphAsOf(student, "1", 1, 50, null).getEdges().size());
    }

    @Test
    @DisplayName("stats 标记：带 asOf 标 asOfApplied=true，不带时为 false")
    void statsFlag() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
        assertTrue((Boolean) store.findSubgraphAsOf(student, "1", 1, 50, at(T1)).getStats().get("asOfApplied"));
        assertFalse((Boolean) store.findSubgraphAsOf(student, "1", 1, 50, null).getStats().get("asOfApplied"));
    }

    @Test
    @DisplayName("asOf 解析：支持带偏移的 ISO 时间，拒绝无偏移与非法格式")
    void parseAsOf() {
        assertEquals(at(T1), GraphAsOfFilter.parse("2026-09-01T01:00:00Z"),
                "同一时刻的 UTC 写法应判定相等");
        assertThrows(IllegalArgumentException.class, () -> GraphAsOfFilter.parse("2026-09-01T09:00:00"));
        assertThrows(IllegalArgumentException.class, () -> GraphAsOfFilter.parse("昨天"));
        assertThrows(IllegalArgumentException.class, () -> GraphAsOfFilter.parse(" "));
    }

    @Test
    @DisplayName("跨时区比较：字符串字典序会判错，这里按时刻比较")
    void crossZoneComparison() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), "2026-09-01T09:00:00+08:00");
        assertEquals(1, store.findSubgraphAsOf(student, "1", 1, 50,
                GraphAsOfFilter.parse("2026-09-01T01:00:00Z")).getEdges().size(),
                "同一时刻不同时区写法应判定可见");
        assertEquals(0, store.findSubgraphAsOf(student, "1", 1, 50,
                GraphAsOfFilter.parse("2026-09-01T00:59:59Z")).getEdges().size());
    }

    // ---- 以下为设计文档 §4.1 / §4.2 的补充用例：时间窗边界、属性裁剪、avg 还原、存量迁移 ----

    @Test
    @DisplayName("A-04/A-05 边界：恰好等于 validFrom 可见，恰好等于 validTo 不可见")
    void edgeWindowBoundaries() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
        store.closeEdge(student, "1", joins, "9", T2);

        assertEquals(1, store.findSubgraphAsOf(student, "1", 1, 50, at(T1)).getEdges().size(),
                "validFrom == asOf 属于区间左端，可见");
        assertEquals(0, store.findSubgraphAsOf(student, "1", 1, 50, at(T2)).getEdges().size(),
                "validTo == asOf 属于右端开区间，不可见");
        assertEquals(1, store.findSubgraphAsOf(student, "1", 1, 50,
                at("2026-09-01T09:59:59+08:00")).getEdges().size(), "右端前一秒仍可见");
        assertEquals(0, store.findSubgraphAsOf(student, "1", 1, 50,
                at("2026-09-01T10:00:01+08:00")).getEdges().size(), "右端后一秒已关闭");
    }

    @Test
    @DisplayName("A-02/A-03 未来时刻：早于建立不可见，晚于关闭也不可见")
    void futureEdgeInvisible() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of(), T1);
        assertEquals(0, store.findSubgraphAsOf(student, "1", 1, 50, at(T0)).getEdges().size(),
                "建立之前没有这条边");
        assertEquals(1, store.findSubgraphAsOf(student, "1", 1, 50, at("2030-01-01T00:00:00+08:00"))
                .getEdges().size(), "未关闭的边在未来仍有效");
    }

    @Test
    @DisplayName("A-07 多段历史：同一对节点三段，asOf 落在中间段时只返回中间那段")
    void multipleSegmentsMiddleWindow() {
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of("seg", "第一次"), T0);
        store.closeEdge(student, "1", joins, "9", T1);
        store.upsertEdgeVersioned(student, "1", joins, "9", Map.of("seg", "第二次"), T2);
        store.closeEdge(student, "1", joins, "9", T3);

        List<GraphEdge> mid = store.findSubgraphAsOf(student, "1", 1, 50,
                at("2026-09-01T10:30:00+08:00")).getEdges();
        assertEquals(1, mid.size(), "中间时刻只有一段有效");
        assertEquals("第二次", mid.get(0).getProps().get("seg"), "取到的应是当时有效的那一段");
    }

    @Test
    @DisplayName("A-08/A-09/A-10 属性裁剪：晚于 asOf 不出现，早于出现，无标记出现")
    void propertyVisibilityMatrix() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("early", 1);
        props.put("earlyObservedAt", T1);
        props.put("late", 2);
        props.put("lateObservedAt", T3);
        props.put("legacy", 3);
        store.upsertNode(student, "1", props);

        Map<String, Object> atT2 = propsOf("S:1", at(T2));
        assertEquals(1, atT2.get("early"), "观测早于 asOf，可见");
        assertFalse(atT2.containsKey("late"), "观测晚于 asOf，当时还没这个值");
        assertEquals(3, atT2.get("legacy"), "无观测标记的存量属性按一直存在处理");
        assertFalse(atT2.containsKey("earlyObservedAt"), "标记本身不对外暴露");
        assertFalse(atT2.containsKey("lateObservedAt"), "晚于 asOf 的标记同样不暴露");
    }

    @Test
    @DisplayName("A-08 属性覆盖：图只存当前值，asOf 落在覆盖之前时该属性不出现而不是回放旧值")
    void propertyOverwriteVisibility() {
        store.upsertNode(student, "1", Map.of("gpa", 3.6, "gpaObservedAt", T1));
        // 覆盖：值变了，观测时间一起前进
        Map<String, Object> overwrite = new LinkedHashMap<>();
        overwrite.put("gpa", 3.9);
        overwrite.put("gpaObservedAt", T3);
        store.upsertNode(student, "1", overwrite);

        // 节点只存当前值，没有逐次观测序列：历史值已经被覆盖掉了。
        // 这里能做且不撒谎的是"不展示未来写入的值"，而不是回放旧值。
        assertFalse(propsOf("S:1", at(T2)).containsKey("gpa"),
                "asOf 早于本次观测，旧值已不可得，不能拿新值冒充");
        assertEquals(3.9, ((Number) propsOf("S:1", at(T3)).get("gpa")).doubleValue(), 1e-9,
                "asOf 落在覆盖之后，看到的是当前值");
    }

    @Test
    @DisplayName("A-11 avg 还原：_sum/_n 还原成均值，两个辅助属性不外露")
    void avgRestored() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("ratingScore_sum", 17.5);
        props.put("ratingScore_n", 5);
        props.put("ratingScoreObservedAt", T1);
        store.upsertNode(student, "1", props);

        Map<String, Object> out = propsOf("S:1", at(T2));
        assertEquals(3.5, ((Number) out.get("ratingScore")).doubleValue(), 1e-9, "17.5 / 5 = 3.5");
        assertFalse(out.containsKey("ratingScore_sum"), "辅助属性不该外露");
        assertFalse(out.containsKey("ratingScore_n"), "辅助属性不该外露");
    }

    @Test
    @DisplayName("A-11 avg 还原：分母为 0 时不输出该键，不产出 Infinity")
    void avgWithZeroCount() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("ratingScore_sum", 0d);
        props.put("ratingScore_n", 0d);
        store.upsertNode(student, "1", props);

        Map<String, Object> out = propsOf("S:1", at(T2));
        assertFalse(out.containsKey("ratingScore"), "0 次观测没有均值可言");
        assertFalse(out.containsKey("ratingScore_sum"));
    }

    @Test
    @DisplayName("A-11 avg 还原：辅助属性观测晚于 asOf 时整组不出现，不能凭空造出均值")
    void avgHiddenWhenObservedLater() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("ratingScore_sum", 20d);
        props.put("ratingScore_n", 4);
        props.put("ratingScoreObservedAt", T3);
        store.upsertNode(student, "1", props);

        Map<String, Object> out = propsOf("S:1", at(T2));
        assertFalse(out.containsKey("ratingScore"), "整组观测晚于 asOf，当时还没有这批数据");
        assertFalse(out.containsKey("ratingScore_sum"), "辅助属性同样不该漏出来");
        assertEquals(5d, ((Number) propsOf("S:1", at(T3)).get("ratingScore")).doubleValue(), 1e-9,
                "到了观测时刻之后就能看到均值");
    }

    @Test
    @DisplayName("P-04 asOf=null 与改造前一致：属性不做裁剪，但 avg 仍还原")
    void nullAsOfKeepsRegression() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("late", 2);
        props.put("lateObservedAt", T3);
        props.put("ratingScore_sum", 9d);
        props.put("ratingScore_n", 3);
        store.upsertNode(student, "1", props);

        Map<String, Object> out = propsOf("S:1", null);
        assertEquals(2, out.get("late"), "不传 asOf 不裁剪属性，行为与改造前一致");
        assertEquals(3.0, ((Number) out.get("ratingScore")).doubleValue(), 1e-9,
                "avg 还原是读侧口径，与是否带 asOf 无关");
        assertFalse(out.containsKey("lateObservedAt"), "观测标记任何时候都不外露");
    }

    @Test
    @DisplayName("存量迁移：补基准观测时间后，asOf 落在业务时刻上仍能看到存量属性")
    void migratedLegacyPropsStayVisible() {
        // 迁移前的存量属性：没有观测标记
        store.upsertNode(student, "1", Map.of("name", "甲", "deptId", "1"));
        // 迁移动作：只补标记，不改值
        store.setNodeProperty(student, "1", "name" + GraphAsOfFilter.OBSERVED_AT_SUFFIX,
                GraphAsOfFilter.MIGRATED_OBSERVED_AT_TEXT);
        store.setNodeProperty(student, "1", "deptId" + GraphAsOfFilter.OBSERVED_AT_SUFFIX,
                GraphAsOfFilter.MIGRATED_OBSERVED_AT_TEXT);

        Map<String, Object> after = propsOf("S:1", at("2026-03-05T14:00:00+08:00"));
        assertEquals("甲", after.get("name"), "迁移基准早于业务时刻，存量属性可见性不倒退");
        assertEquals("1", after.get("deptId"));
        assertFalse(after.containsKey("nameObservedAt"), "标记不外露");

        assertEquals("甲", propsOf("S:1", GraphAsOfFilter.MIGRATED_OBSERVED_AT).get("name"),
                "恰好等于迁移基准时也可见");
    }

    @Test
    @DisplayName("存量迁移：迁移基准早于全部场景业务时间，任意业务时刻的可见性等价于改造前")
    void migratedBaselinePrecedesBusinessTime() {
        assertTrue(GraphAsOfFilter.MIGRATED_OBSERVED_AT.isBefore(at("2026-03-05T14:00:00+08:00")),
                "基准 2026-01-01 必须早于三份场景配置里最早的业务时间");
    }

    @Test
    @DisplayName("A-12 asOf 非法格式：消息里带示例，便于调用方自查")
    void parseAsOfMessageHasExample() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> GraphAsOfFilter.parse("2026-09-01"));
        assertTrue(e.getMessage().contains("2026-09-01T08:00:00+08:00"), e.getMessage());
    }

    /** 取指定节点在 asOf 下的对外属性；节点不存在时直接失败。 */
    private Map<String, Object> propsOf(String gid, Instant asOf) {
        return store.findSubgraphAsOf(student, "1", 1, 50, asOf).getNodes().stream()
                .filter(n -> gid.equals(n.getId())).findFirst().orElseThrow().getProps();
    }
}
