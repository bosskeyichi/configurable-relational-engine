package com.campus.graph.algorithm;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 算法的输入快照：与存储无关的纯内存图。
 *
 * <p>设计目的：让 PageRank / 标签传播 / 连通图三个算法<b>不依赖 Neo4j 与 Spark</b> 即可运行与单测，
 * 从而保证"算法结果可复现"（同 seed、同输入 → 同输出）。full 档由 Spark GraphX 作业产出等价结果，
 * lite 档用本类 + {@link AlgoEngine} 在 JVM 内计算（架构 ADR-17 双档要求）。
 */
public class GraphSnapshot {

    /** 全局 id，如 S:20210001 */
    private final List<String> nodeIds = new ArrayList<>();
    private final Map<String, String> nodeTypeById = new LinkedHashMap<>();
    /** 节点属性快照（name/deptId/pagerank/communityLabel 等），供推荐与标签接口直接读，避免逐条回查 Neo4j */
    private final Map<String, Map<String, Object>> attributes = new LinkedHashMap<>();
    /** 有向边（source -> target），仅保留两端都在快照中的边 */
    private final List<Edge> edges = new ArrayList<>();

    public GraphSnapshot() {
    }

    public GraphSnapshot addNode(String globalId, String nodeType) {
        if (!nodeTypeById.containsKey(globalId)) {
            nodeIds.add(globalId);
            nodeTypeById.put(globalId, nodeType);
        }
        return this;
    }

    /** 带属性的节点（算法本身不需要属性，推荐/标签展示需要） */
    public GraphSnapshot addNode(String globalId, String nodeType, Map<String, Object> props) {
        addNode(globalId, nodeType);
        if (props != null && !props.isEmpty()) {
            attributes.computeIfAbsent(globalId, k -> new LinkedHashMap<>()).putAll(props);
        }
        return this;
    }

    /** 取某节点属性，永远不返回 null（无属性时返回空 Map） */
    public Map<String, Object> getAttributes(String globalId) {
        return attributes.getOrDefault(globalId, Map.of());
    }

    public Map<String, Map<String, Object>> attributesView() {
        return attributes;
    }

    /** 按类型返回节点 id 列表，顺序稳定（与输入顺序一致） */
    public List<String> nodeIdsOfType(String label) {
        List<String> out = new ArrayList<>();
        for (String id : nodeIds) {
            if (label.equalsIgnoreCase(nodeTypeById.get(id))) {
                out.add(id);
            }
        }
        return out;
    }

    public GraphSnapshot addEdge(String source, String target, String type) {
        return addEdge(source, target, type, 1d);
    }

    /**
     * 带权重的加边。
     *
     * <p>为什么需要这个重载：场景配置里的 GUARANTEES / 权重字段此前进不了算法——
     * {@link Edge} 没有 weight 字段，{@link PageRankCalculator} 虽然支持
     * {@code edgeWeights} 映射，但快照构建时传不进来，于是所有边一律等权。
     * 结果是一条「室友」关系和一条「选课」关系对 PageRank 的贡献完全相同，
     * 而业务上它们的强度差着数量级。
     *
     * <p>权重为负或非有限值一律按 1.0 处理：配置写错不该让排名结果变成 NaN。
     */
    public GraphSnapshot addEdge(String source, String target, String type, double weight) {
        if (nodeTypeById.containsKey(source) && nodeTypeById.containsKey(target)) {
            double w = Double.isFinite(weight) && weight >= 0 ? weight : 1d;
            edges.add(new Edge(source, target, type, w));
        }
        return this;
    }

    public List<String> getNodeIds() {
        return nodeIds;
    }

    public Map<String, String> getNodeTypeById() {
        return nodeTypeById;
    }

    public List<Edge> getEdges() {
        return edges;
    }

    public int nodeCount() {
        return nodeIds.size();
    }

    public int edgeCount() {
        return edges.size();
    }

    public boolean isEmpty() {
        return nodeIds.isEmpty();
    }

    public Collection<Edge> edgesOf(String type) {
        List<Edge> out = new ArrayList<>();
        for (Edge e : edges) {
            if (e.type.equalsIgnoreCase(type)) {
                out.add(e);
            }
        }
        return out;
    }

    /** 有向边 */
    public static final class Edge {
        public final String source;
        public final String target;
        public final String type;
        /** 边权：默认 1.0（等权）。来自场景配置的 GUARANTEES 等权重字段。 */
        public final double weight;

        public Edge(String source, String target, String type) {
            this(source, target, type, 1d);
        }

        public Edge(String source, String target, String type, double weight) {
            this.source = source;
            this.target = target;
            this.type = type;
            this.weight = weight;
        }
    }
}
