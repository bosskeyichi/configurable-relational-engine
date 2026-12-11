package com.campus.graph.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 子图数据。字段名与 docs/API契约.md §4.1 完全一致，
 * 同时附带 {@code g6} 段供 AntV G6 直接渲染（不做二次转换）。
 */
public class GraphView {

    private List<GraphNode> nodes = new ArrayList<>();
    private List<GraphEdge> edges = new ArrayList<>();
    private Map<String, Object> stats = new LinkedHashMap<>();
    /** AntV G6 需要的 {nodes:[{id,label,data,style}], edges:[{id,source,target,label}]} */
    private Map<String, Object> g6 = new LinkedHashMap<>();
    /**
     * 3D 星图渲染派生（见 docs/图谱3D接口适配方案.md）。
     *
     * <p>与 g6 段并存：g6 段服务既有 2D 视图，改它会连带 2D 前端与冒烟断言一起动；
     * 星图需要的颜色、度数、坐标是另一套口径，单开一段互不影响。
     */
    private Map<String, Object> render = new LinkedHashMap<>();

    public List<GraphNode> getNodes() {
        return nodes;
    }

    public void setNodes(List<GraphNode> nodes) {
        this.nodes = nodes;
    }

    public List<GraphEdge> getEdges() {
        return edges;
    }

    public void setEdges(List<GraphEdge> edges) {
        this.edges = edges;
    }

    public Map<String, Object> getStats() {
        return stats;
    }

    public void setStats(Map<String, Object> stats) {
        this.stats = stats;
    }

    public Map<String, Object> getG6() {
        return g6;
    }

    public void setG6(Map<String, Object> g6) {
        this.g6 = g6;
    }

    public Map<String, Object> getRender() {
        return render;
    }

    public void setRender(Map<String, Object> render) {
        this.render = render == null ? new LinkedHashMap<>() : render;
    }
}
