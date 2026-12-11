package com.campus.graph.service;

import com.campus.graph.domain.GraphEdge;
import com.campus.graph.domain.GraphNode;
import com.campus.graph.domain.GraphView;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 3D 星图渲染派生（docs/图谱3D接口适配方案.md §3 R-01～R-09）。
 *
 * <p>重点不是字段"有没有"，而是两条容易回归的性质：
 * 坐标必须可复现（同一数据集两次布局一致，设计规范 6.4 第一条），
 * 以及派生过程不能改写 asOf/租户/权限这三个口径的产物。
 */
class StarMapFormatterTest {

    private final StarMapFormatter formatter = new StarMapFormatter();

    private static GraphNode node(String id, String label, String name) {
        return new GraphNode(id, label, name);
    }

    private static GraphEdge edge(String id, String source, String target, String type) {
        return new GraphEdge(id, source, target, type);
    }

    /** 一个中心学生 + 三门课 + 两个社团，够覆盖分带、度数与三档透明。 */
    private static GraphView sampleView() {
        GraphView view = new GraphView();
        view.getNodes().add(node("S:1", "Student", "甲"));
        view.getNodes().add(node("C:1001", "Course", "高等数学"));
        view.getNodes().add(node("C:1002", "Course", "机器学习"));
        view.getNodes().add(node("C:1003", "Course", "大学物理"));
        view.getNodes().add(node("B:301", "Club", "算法社"));
        view.getEdges().add(edge("E:1", "S:1", "C:1001", "TAKES"));
        view.getEdges().add(edge("E:2", "S:1", "C:1002", "TAKES"));
        view.getEdges().add(edge("E:3", "S:1", "C:1003", "TAKES"));
        view.getEdges().add(edge("E:4", "S:1", "B:301", "JOINS"));
        return view;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> nodesOf(Map<String, Object> render) {
        return (List<Map<String, Object>>) render.get("nodes");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> edgesOf(Map<String, Object> render) {
        return (List<Map<String, Object>>) render.get("edges");
    }

    private static Map<String, Map<String, Object>> byId(List<Map<String, Object>> items) {
        Map<String, Map<String, Object>> map = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            map.put((String) item.get("id"), item);
        }
        return map;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> positionOf(Map<String, Object> node) {
        return (Map<String, Object>) node.get("position");
    }

    @Test
    @DisplayName("R-01 坐标确定性：同一视图两次派生逐位相等，节点顺序打乱后按 id 取到的坐标不变")
    void deterministicPositions() {
        GraphView view = sampleView();
        Map<String, Map<String, Object>> first = byId(nodesOf(formatter.toRender(view)));
        Map<String, Map<String, Object>> second = byId(nodesOf(formatter.toRender(view)));

        for (String id : first.keySet()) {
            assertEquals(positionOf(first.get(id)), positionOf(second.get(id)),
                    "同一视图两次派生必须同坐标：" + id);
        }

        // 打乱入参顺序：坐标按 id 定位，不能随遍历序变化
        GraphView shuffled = new GraphView();
        List<GraphNode> reversed = new ArrayList<>(view.getNodes());
        java.util.Collections.reverse(reversed);
        shuffled.getNodes().addAll(reversed);
        shuffled.getEdges().addAll(view.getEdges());
        Map<String, Map<String, Object>> third = byId(nodesOf(formatter.toRender(shuffled)));
        for (String id : first.keySet()) {
            assertEquals(positionOf(first.get(id)), positionOf(third.get(id)),
                    "入参顺序不该影响坐标：" + id);
        }
    }

    @Test
    @DisplayName("R-02 环带分层：中心 ring=-1 且落在原点，其余按类型分带并在半径附近")
    void ringsByType() {
        Map<String, Map<String, Object>> nodes = byId(nodesOf(formatter.toRender(sampleView())));

        assertEquals(-1, nodes.get("S:1").get("ring"), "中心节点不分带");
        assertEquals(0d, positionOf(nodes.get("S:1")).get("x"), "中心节点落在原点");
        assertEquals(0d, positionOf(nodes.get("S:1")).get("z"), "中心节点落在原点");

        // 带号取类型在目录里的位次；中心节点独占 -1，不占带号，所以 Course 落在 1
        assertEquals(1, nodes.get("C:1001").get("ring"), "Course 在目录里排第二，带号 1");
        assertEquals(nodes.get("C:1001").get("ring"), nodes.get("C:1002").get("ring"), "同类型同带");
        assertEquals(nodes.get("C:1001").get("ring"), nodes.get("C:1003").get("ring"), "同类型同带");
        assertEquals(2, nodes.get("B:301").get("ring"), "Club 在目录里排第四，带号 3 被压到最外带 2");

        // 环带半径越大，节点到原点的水平距离越大
        Map<String, Object> course = positionOf(nodes.get("C:1001"));
        double courseRadius = Math.hypot((Double) course.get("x"), (Double) course.get("z"));
        assertTrue(courseRadius > 60d, "带内节点不该挤在原点附近，实际 " + courseRadius);
    }

    @Test
    @DisplayName("R-03 同带不重叠：同带两两夹角不小于槽位角距的 0.99 倍")
    void noOverlapInsideRing() {
        Map<String, Map<String, Object>> nodes = byId(nodesOf(formatter.toRender(sampleView())));
        List<String> courseIds = List.of("C:1001", "C:1002", "C:1003");
        double slot = 2 * Math.PI / courseIds.size();

        for (int i = 0; i < courseIds.size(); i++) {
            for (int j = i + 1; j < courseIds.size(); j++) {
                Map<String, Object> a = positionOf(nodes.get(courseIds.get(i)));
                Map<String, Object> b = positionOf(nodes.get(courseIds.get(j)));
                double angleA = Math.atan2((Double) a.get("z"), (Double) a.get("x"));
                double angleB = Math.atan2((Double) b.get("z"), (Double) b.get("x"));
                double diff = Math.abs(angleA - angleB);
                diff = Math.min(diff, 2 * Math.PI - diff);
                assertTrue(diff >= slot * 0.99,
                        courseIds.get(i) + " 与 " + courseIds.get(j) + " 角距 " + diff + " 小于槽位 " + slot);
            }
        }
    }

    @Test
    @DisplayName("R-04 类型色与设计规范 6.3 一致，未登记类型回退中性灰")
    void darkColorsMatchSpec() {
        Map<String, String> expected = Map.of(
                "Student", "#8fd8ff",
                "Course", "#4ade9c",
                "Club", "#f2b04a",
                "Teacher", "#f27d6a",
                "Dept", "#b48cff",
                "Dorm", "#9aa5b5"
        );
        GraphView view = new GraphView();
        for (Map.Entry<String, String> e : expected.entrySet()) {
            view.getNodes().add(node("X:" + e.getKey(), e.getKey(), e.getKey()));
        }
        view.getNodes().add(node("X:Worker", "Worker", "接单者"));

        Map<String, Map<String, Object>> nodes = byId(nodesOf(formatter.toRender(view)));
        for (Map.Entry<String, String> e : expected.entrySet()) {
            assertEquals(e.getValue(), nodes.get("X:" + e.getKey()).get("color"),
                    e.getKey() + " 的颜色必须与设计规范 6.3 一致");
        }
        assertEquals("#8395a7", nodes.get("X:Worker").get("color"), "未登记类型回退中性灰");
    }

    @Test
    @DisplayName("R-05 尺寸度数加权：0 度取下限、1 度 3.35、中心恒取上限")
    void sizeGrowsWithDegree() {
        GraphView view = new GraphView();
        view.getNodes().add(node("S:0", "Student", "中心"));
        // 孤点：无任何边，度数为 0，且不是中心（中心按度数最大挑）
        view.getNodes().add(node("C:solo", "Course", "孤课"));
        for (int i = 1; i <= 9; i++) {
            view.getNodes().add(node("C:" + i, "Course", "课" + i));
            view.getEdges().add(edge("E:s" + i, "S:0", "C:" + i, "TAKES"));
        }
        Map<String, Map<String, Object>> nodes = byId(nodesOf(formatter.toRender(view)));

        // 中心节点（度数 9）恒取上限：核心亮度与半径不随度数抖
        assertEquals(-1, nodes.get("S:0").get("ring"));
        assertEquals(6.0d, ((Double) nodes.get("S:0").get("size")).doubleValue(), 0.001,
                "中心节点取上限");
        // 0 度非中心节点取下限
        assertEquals(0, nodes.get("C:solo").get("degree"));
        assertEquals(3.0d, ((Double) nodes.get("C:solo").get("size")).doubleValue(), 0.001,
                "0 度取下限");
        // 1 度 = 3.0 + 1×0.35
        assertEquals(1, nodes.get("C:1").get("degree"));
        assertEquals(3.35d, ((Double) nodes.get("C:1").get("size")).doubleValue(), 0.001,
                "1 度 = 3.0 + 1×0.35");
    }

    @Test
    @DisplayName("R-06 边透明三档：度数 1/5/9 分别为 0.12/0.20/0.30，边色取源节点色")
    void edgeOpacityTiers() {
        GraphView view = new GraphView();
        view.getNodes().add(node("S:low", "Student", "低"));
        view.getNodes().add(node("C:low", "Course", "低课"));
        view.getEdges().add(edge("E:low", "S:low", "C:low", "TAKES"));

        view.getNodes().add(node("S:mid", "Student", "中"));
        for (int i = 0; i < 5; i++) {
            view.getNodes().add(node("C:mid" + i, "Course", "中课" + i));
            view.getEdges().add(edge("E:mid" + i, "S:mid", "C:mid" + i, "TAKES"));
        }
        view.getNodes().add(node("S:high", "Student", "高"));
        for (int i = 0; i < 9; i++) {
            view.getNodes().add(node("C:high" + i, "Course", "高课" + i));
            view.getEdges().add(edge("E:high" + i, "S:high", "C:high" + i, "TAKES"));
        }

        Map<String, Map<String, Object>> edges = byId(edgesOf(formatter.toRender(view)));
        assertEquals(0.12d, edges.get("E:low").get("opacity"));
        assertEquals(0.20d, edges.get("E:mid0").get("opacity"));
        assertEquals(0.30d, edges.get("E:high0").get("opacity"));
        assertEquals("#8fd8ff", edges.get("E:low").get("color"), "边色取源节点类型色");
    }

    @Test
    @DisplayName("R-07 空图与单节点：空图返回空数组不抛异常，单节点只有原心")
    void emptyAndSingleNode() {
        Map<String, Object> empty = formatter.toRender(new GraphView());
        assertTrue(nodesOf(empty).isEmpty());
        assertTrue(edgesOf(empty).isEmpty());
        assertEquals(1, empty.get("version"));

        GraphView single = new GraphView();
        single.getNodes().add(node("S:only", "Student", "独"));
        Map<String, Object> render = formatter.toRender(single);
        assertEquals(1, nodesOf(render).size());
        Map<String, Object> only = nodesOf(render).get(0);
        assertEquals(-1, only.get("ring"));
        assertEquals(0d, positionOf(only).get("x"));
        assertEquals(0d, positionOf(only).get("y"));
        assertEquals(0d, positionOf(only).get("z"));
    }

    @Test
    @DisplayName("R-08 口径不被改写：派生前后 nodes/edges/stats/g6 内容不变")
    void doesNotMutateView() {
        GraphView view = sampleView();
        view.getStats().put("asOfApplied", true);
        view.getStats().put("depth", 2);
        Map<String, Object> g6Before = new LinkedHashMap<>();
        g6Before.put("nodes", List.of());
        view.setG6(g6Before);

        int nodeCount = view.getNodes().size();
        int edgeCount = view.getEdges().size();
        String firstNodeId = view.getNodes().get(0).getId();

        formatter.toRender(view);

        assertEquals(nodeCount, view.getNodes().size(), "派生不该增删节点");
        assertEquals(edgeCount, view.getEdges().size(), "派生不该增删边");
        assertEquals(firstNodeId, view.getNodes().get(0).getId(), "派生不该重排节点");
        assertEquals(true, view.getStats().get("asOfApplied"), "asOfApplied 不许被改写");
        assertEquals(2, view.getStats().get("depth"));
        assertEquals(g6Before, view.getG6(), "g6 段原样保留");
        assertFalse(view.getStats().containsKey("ring"), "派生字段不许写回 stats");
    }

    @Test
    @DisplayName("R-09 asOf 视图不新增边：render.edges 数量与 edges 一致")
    void renderEdgeCountMatchesView() {
        GraphView view = sampleView();
        // 模拟 asOf 过滤后的历史视图：只剩两条边
        view.getEdges().subList(2, view.getEdges().size()).clear();
        Map<String, Object> render = formatter.toRender(view);

        assertEquals(view.getEdges().size(), edgesOf(render).size(),
                "render 段不许自己造边，也不许漏边");
        for (Map<String, Object> e : edgesOf(render)) {
            assertNotNull(e.get("source"));
            assertNotNull(e.get("target"));
        }
    }
}
