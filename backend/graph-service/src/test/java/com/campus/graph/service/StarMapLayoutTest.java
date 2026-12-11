package com.campus.graph.service;

import com.campus.graph.domain.GraphEdge;
import com.campus.graph.domain.GraphNode;
import com.campus.graph.domain.GraphView;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 3D 星图语义分层（§104 E2-4 附加②）。
 *
 * <p>这一条最容易破坏的恰恰是"不改的"部分：分层方式换了，但层内摆法必须一字不改。
 * 所以用例的重点是"默认路径逐位等价"与"语义模式下仍逐位可复现"，而不是新字段有没有。
 */
class StarMapLayoutTest {

    private final StarMapFormatter formatter = new StarMapFormatter();

    private static GraphNode node(String id, String label) {
        return new GraphNode(id, label, id);
    }

    private static GraphEdge edge(String id, String s, String t, String type) {
        return new GraphEdge(id, s, t, type);
    }

    private static GraphView view() {
        GraphView v = new GraphView();
        v.getNodes().add(node("S:1", "Student"));
        v.getNodes().add(node("S:2", "Student"));
        v.getNodes().add(node("C:1001", "Course"));
        v.getNodes().add(node("B:301", "Club"));
        v.getEdges().add(edge("E:1", "S:1", "C:1001", "TAKES"));
        v.getEdges().add(edge("E:2", "S:1", "B:301", "JOINS"));
        return v;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> nodesOf(Map<String, Object> render) {
        return (List<Map<String, Object>>) render.get("nodes");
    }

    private static Map<String, Map<String, Object>> byId(Map<String, Object> render) {
        Map<String, Map<String, Object>> m = new LinkedHashMap<>();
        for (Map<String, Object> item : nodesOf(render)) {
            m.put((String) item.get("id"), item);
        }
        return m;
    }

    @Test
    @DisplayName("默认分层=TYPE，与不传 layout 的旧入口逐位等价")
    void defaultIsIdenticalToLegacy() {
        Map<String, Map<String, Object>> legacy = byId(formatter.toRender(view()));
        Map<String, Map<String, Object>> typed = byId(formatter.toRender(view(), StarMapLayout.byType()));

        assertEquals(legacy.keySet(), typed.keySet());
        for (String id : legacy.keySet()) {
            assertEquals(legacy.get(id).get("position"), typed.get(id).get("position"), "位置必须逐位相同");
            assertEquals(legacy.get(id).get("ring"), typed.get(id).get("ring"));
        }
    }

    @Test
    @DisplayName("语义模式仍逐位可复现：同一份簇表两次渲染位置完全一致")
    void semanticIsDeterministic() {
        Map<String, String> cluster = Map.of("S:1", "AI", "S:2", "AI", "C:1001", "基础课", "B:301", "AI");
        StarMapLayout layout = StarMapLayout.bySemantic(cluster);

        Map<String, Map<String, Object>> a = byId(formatter.toRender(view(), layout));
        Map<String, Map<String, Object>> b = byId(formatter.toRender(view(), layout));

        for (String id : a.keySet()) {
            assertEquals(a.get(id).get("position"), b.get(id).get("position"));
        }
    }

    @Test
    @DisplayName("同语义簇的节点必进同一带（相近节点自然聚团）")
    void clustersShareRing() {
        // 注意 S:1 是度数最大的中心节点，ring 恒为 -1、不参与分带——那是旧口径，本次不动它。
        // 所以同簇断言取两个非中心节点。
        Map<String, String> cluster = Map.of("S:1", "AI", "S:2", "AI", "C:1001", "基础课", "B:301", "AI");
        Map<String, Map<String, Object>> n = byId(formatter.toRender(view(), StarMapLayout.bySemantic(cluster)));

        assertEquals(n.get("S:2").get("ring"), n.get("B:301").get("ring"), "同簇必须同带");
        assertEquals(-1, n.get("S:1").get("ring"), "中心节点不受分层方式影响");
    }

    @Test
    @DisplayName("换分层会真的改变分带：同一批节点按类型与按语义落到的带不同")
    void semanticDiffersFromType() {
        // 只放两个非中心节点，避开中心 ring=-1 的干扰，才能看清分层依据是否真的换了。
        GraphView v = new GraphView();
        v.getNodes().add(node("S:1", "Student"));
        v.getNodes().add(node("S:2", "Student"));
        v.getNodes().add(node("S:3", "Student"));
        v.getEdges().add(edge("E:1", "S:1", "S:2", "KNOWS"));
        v.getEdges().add(edge("E:2", "S:1", "S:3", "KNOWS"));

        Map<String, String> cluster = Map.of("S:1", "AI", "S:2", "基础课", "S:3", "AI");
        Map<String, Map<String, Object>> typed = byId(formatter.toRender(v, StarMapLayout.byType()));
        Map<String, Map<String, Object>> semantic = byId(formatter.toRender(v, StarMapLayout.bySemantic(cluster)));

        assertEquals(typed.get("S:2").get("ring"), typed.get("S:3").get("ring"), "按类型时同为学生同一带");
        assertFalse(semantic.get("S:2").get("ring").equals(semantic.get("S:3").get("ring")),
                "按语义时不同簇应分到不同带，否则分层选项没生效");
    }

    @Test
    @DisplayName("语义模式下缺簇标签的节点回落类型，不塞进「其他」")
    void missingClusterFallsBackToType() {
        StarMapLayout layout = StarMapLayout.bySemantic(Map.of("S:1", "AI"));
        assertEquals("Student", layout.layerKeyOf("S:2", "Student"));
        assertEquals("AI", layout.layerKeyOf("S:1", "Student"));
    }

    @Test
    @DisplayName("配置解析：写错回落 TYPE 并给出原因；SEMANTIC 但无簇表也回落")
    void parsesConfig() {
        assertFalse(StarMapLayout.parse(Map.of("star.layout", "type"), Map.of()).degraded());
        assertEquals(StarMapLayout.Mode.SEMANTIC,
                StarMapLayout.parse(Map.of("star.layout", "semantic"), Map.of("S:1", "AI")).layout().mode());

        StarMapLayout.ParseResult bad = StarMapLayout.parse(Map.of("star.layout", "galaxy"), Map.of());
        assertTrue(bad.degraded());
        assertEquals(StarMapLayout.Mode.TYPE, bad.layout().mode());
        assertNotNull(bad.fallbackReason());

        StarMapLayout.ParseResult empty = StarMapLayout.parse(Map.of("star.layout", "SEMANTIC"), Map.of());
        assertTrue(empty.degraded(), "空簇表等于所有节点叠一带，不是语义分层");
    }

    @Test
    @DisplayName("mode 为空直接拒绝，不假装拿到默认行为")
    void rejectsNullMode() {
        assertThrows(IllegalArgumentException.class, () -> new StarMapLayout(null, Map.of()));
    }

    @Test
    @DisplayName("层键排序稳定：字典序，两次结果一致")
    void ordersLayersStably() {
        assertEquals(List.of("A", "B", "C"), StarMapLayout.orderedLayers(List.of("C", "A", "B", "A")));
    }
}
