package com.campus.graph.service;

import com.campus.graph.domain.GraphEdge;
import com.campus.graph.domain.GraphNode;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphView;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RelationType;
import com.campus.graph.domain.RelationTypeRef;
import com.campus.graph.engine.GraphSceneTypes;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AntV G6 数据格式转换。
 *
 * <p>G6 的 {@code graph.data({nodes, edges})} 只需要：
 * <pre>
 * nodes: [{ id, label, data:{...}, style:{fill,stroke,size} }]
 * edges: [{ id, source, target, label, style:{stroke,endArrow} }]
 * </pre>
 * 前端不再做任何二次映射，选中节点/拖拽/高亮所需的业务属性都在 {@code data} 里，
 * 这是"图可视化取数"能直接用 G6 渲染的关键。
 *
 * <p>颜色与形状规则（与 docs/architecture.html 的视觉语言一致）：
 * 学生=蓝、课程=橙、教师=紫、社团=绿、宿舍=青、院系/专业=灰。
 */
@Component
public class G6Formatter {

    private static final Map<String, String> COLORS = Map.of(
            "Student", "#4f8cff",
            "Course", "#ff9f43",
            "Teacher", "#a55eea",
            "Club", "#26de81",
            "Dorm", "#45aaf2",
            "Dept", "#8395a7",
            "Major", "#778ca3"
    );

    private static final Map<String, Integer> SIZES = Map.of(
            "Student", 36,
            "Course", 30,
            "Teacher", 28,
            "Club", 26,
            "Dorm", 22,
            "Dept", 24,
            "Major", 22
    );

    /** 场景装配可为空：为空时按枚举翻译中文名，行为与改造前一致。 */
    private final GraphSceneTypes sceneTypes;

    public G6Formatter() {
        this(null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public G6Formatter(GraphSceneTypes sceneTypes) {
        this.sceneTypes = sceneTypes;
    }

    private GraphTypeCatalog catalog() {
        return sceneTypes == null ? GraphTypeCatalog.ofEnums() : sceneTypes.catalog();
    }

    /**
     * 转成 G6 的 {nodes, edges}。
     */
    public Map<String, Object> toG6(GraphView view) {
        List<Map<String, Object>> nodes = new ArrayList<>();
        List<Map<String, Object>> edges = new ArrayList<>();
        for (GraphNode n : view.getNodes()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", n.getId());
            item.put("label", n.getName() == null ? n.getId() : n.getName());
            item.put("type", n.getLabel());
            item.put("data", dataOf(n));
            item.put("style", styleOf(n));
            nodes.add(item);
        }
        for (GraphEdge e : view.getEdges()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", e.getId());
            item.put("source", e.getSource());
            item.put("target", e.getTarget());
            item.put("label", cnNameOf(e.getType()));
            item.put("type", e.getType());
            item.put("style", edgeStyleOf(e));
            edges.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nodes", nodes);
        out.put("edges", edges);
        out.put("layout", layoutSuggestion(nodes.size()));
        return out;
    }

    /**
     * 节点业务数据（G6 的 data 字段），保留原始属性并补充可直接展示的中文类型名。
     */
    private Map<String, Object> dataOf(GraphNode n) {
        Map<String, Object> data = new LinkedHashMap<>(n.getProps());
        data.put("nodeType", n.getLabel());
        data.put("nodeTypeCn", catalog().byLabel(n.getLabel())
                .map(t -> t.getCnName()).orElse(n.getLabel()));
        return data;
    }

    private Map<String, Object> styleOf(GraphNode n) {
        String color = COLORS.getOrDefault(n.getLabel(), "#8395a7");
        int size = SIZES.getOrDefault(n.getLabel(), 24);
        Map<String, Object> style = new LinkedHashMap<>();
        style.put("fill", color);
        style.put("stroke", color);
        style.put("lineWidth", 1.5);
        style.put("size", size);
        // 大屏需要：PageRank 高的节点更大（架构 §6.2「G6 节点大小」）
        Object pagerank = n.getProps().get("pagerank");
        if (pagerank instanceof Number num) {
            style.put("size", size + (int) Math.round(num.doubleValue() * 400));
        }
        return style;
    }

    private Map<String, Object> edgeStyleOf(GraphEdge e) {
        Map<String, Object> style = new LinkedHashMap<>();
        style.put("stroke", "#c8d6e5");
        style.put("lineWidth", 1.2);
        style.put("endArrow", Boolean.TRUE);
        if ("ROOMMATE".equalsIgnoreCase(e.getType())) {
            style.put("lineDash", List.of(4, 4));
            style.put("endArrow", Boolean.FALSE);
        }
        return style;
    }

    private String cnNameOf(String relationType) {
        return catalog().relation(relationType).map(RelationTypeRef::getCnName).orElseGet(
                () -> RelationType.of(relationType).map(RelationType::getCnName).orElse(relationType));
    }

    /** 节点少用 force，多了用 concentric/dagre 才有可读性 */
    private Map<String, Object> layoutSuggestion(int nodeCount) {
        Map<String, Object> layout = new LinkedHashMap<>();
        layout.put("type", nodeCount <= 120 ? "force" : "concentric");
        layout.put("preventOverlap", Boolean.TRUE);
        return layout;
    }
}
