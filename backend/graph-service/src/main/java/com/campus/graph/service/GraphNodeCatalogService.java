package com.campus.graph.service;

import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 图节点目录（供 ai-service 回填语义向量时取节点清单）。
 *
 * <h3>为什么要有这个服务</h3>
 * 回填要向 {@code graph_node_embedding} 写"某个节点的语义向量"，前提是知道图里有哪些节点、
 * 各自的类型与属性。此前没有这条出口：算法接口只产出 PageRank/社群结果，子图接口要已知中心节点。
 * 于是回填只能靠调用方自己拼一份节点清单——那等于让 ai 侧维护第二份"图里有什么"的认知，
 * 与 graph-service 迟早对不上。
 *
 * <h3>为什么不直接查 Neo4j</h3>
 * 单写者原则（ADR-07）约束的是写，但读也一并收敛更好：存储实现有 Neo4j 与内存两套，
 * 直连其中一套就等于在 ai 侧绑死了当前档位。这里统一走 {@link GraphStore#loadSnapshot}，
 * 两种实现同一条路径，lite 档与 full 档的返回结构一致。
 *
 * <h3>为什么快照要全量而不是按类型逐个查</h3>
 * 一次快照拿全图再在内存里按类型切片，比每种类型各查一次少 N-1 次全图遍历。
 * 上限由 {@code graph.query.max-nodes} 控制（默认 5000），超限部分截断并在结果里显式标出
 * {@code truncated}——静默少一半节点会让回填后的向量覆盖率看起来正常而实际缺一大块。
 */
@Service
public class GraphNodeCatalogService {

    private static final Logger log = LoggerFactory.getLogger(GraphNodeCatalogService.class);

    /** 单页节点上限。与 API 契约的分页上限保持一致，避免另一套口径。 */
    public static final int MAX_PAGE_SIZE = 500;

    private final GraphStore graphStore;
    private final GraphProperties props;
    /** 全场景标签由它提供；为 null 时（旧调用方/单测）退回当前场景，行为与改造前一致。 */
    private final com.campus.graph.engine.GraphSceneTypes sceneTypes;

    public GraphNodeCatalogService(GraphStore graphStore, GraphProperties props) {
        this(graphStore, props, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public GraphNodeCatalogService(GraphStore graphStore, GraphProperties props,
                                   com.campus.graph.engine.GraphSceneTypes sceneTypes) {
        this.graphStore = graphStore;
        this.props = props;
        this.sceneTypes = sceneTypes;
    }

    /**
     * 一页节点。
     *
     * @param nodeType 只取该标签的节点；null 或空表示全部类型
     * @param page     1 起
     * @param size     本页条数，超过 {@link #MAX_PAGE_SIZE} 收敛
     */
    public Map<String, Object> page(String nodeType, int page, int size) {
        int p = Math.max(1, page);
        int s = Math.max(1, Math.min(MAX_PAGE_SIZE, size));

        GraphSnapshot snapshot = loadOrFail();
        String typeFilter = nodeType == null || nodeType.isBlank() ? null : nodeType.trim();

        List<String> ids = new ArrayList<>();
        for (String id : snapshot.getNodeIds()) {
            if (typeFilter == null || typeFilter.equalsIgnoreCase(snapshot.getNodeTypeById().get(id))) {
                ids.add(id);
            }
        }

        long total = ids.size();
        int from = (p - 1) * s;
        List<Map<String, Object>> items = new ArrayList<>();
        if (from < ids.size()) {
            int to = Math.min(ids.size(), from + s);
            for (String id : ids.subList(from, to)) {
                items.add(toItem(snapshot, id));
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page", p);
        out.put("size", s);
        out.put("total", total);
        out.put("totalPages", total == 0 ? 0 : (total + s - 1) / s);
        out.put("items", items);
        // 快照本身可能被 max-nodes 截断：这个标记必须透传，否则调用方会把"取了 5000 条"
        // 误当成"图里一共 5000 个节点"。
        out.put("snapshotTruncated", snapshot.nodeCount() >= maxNodes());
        return out;
    }

    /** 全图规模与按类型分布，供回填前后核对"账是否对得上"。 */
    public Map<String, Object> stats() {
        GraphSnapshot snapshot = loadOrFail();
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (String id : snapshot.getNodeIds()) {
            String label = snapshot.getNodeTypeById().get(id);
            byType.merge(label == null ? "Unknown" : label, 1, Integer::sum);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nodeCount", snapshot.nodeCount());
        out.put("edgeCount", snapshot.edgeCount());
        out.put("byType", byType);
        out.put("maxNodes", maxNodes());
        out.put("snapshotTruncated", snapshot.nodeCount() >= maxNodes());
        return out;
    }

    /**
     * 每个图标签挑一个真实存在的业务主键，供界面做「中心 ID 示例」。
     *
     * <p>为什么必须取图里的节点而不是配置里的字面量：中心 ID 是业务主键
     * （employeeId / doctorId），配置里只有 idPrefix 与 businessKey 字段名，
     * 写死一个示例就会与实际灌入的数据对不上，用户照着填只会查到「节点不存在」。
     *
     * <p>为什么一次快照而不是每种类型查一次：按类型逐个查会把全图遍历 N 遍，
     * 而这里只需要每种类型的第一条。快照上限与节点目录一致（max-nodes），
     * 超出部分取不到时返回空，由调用方标注「未提供示例」，不拿标签冒充编号。
     */
    public Map<String, String> sampleBusinessIds() {
        GraphSnapshot snapshot = loadOrFail();
        Map<String, String> out = new LinkedHashMap<>();
        for (String id : snapshot.getNodeIds()) {
            String label = snapshot.getNodeTypeById().get(id);
            if (label == null || label.isBlank() || out.containsKey(label)) {
                continue;
            }
            // 先剥租户前缀再剥类型前缀：顺序反过来会先撞上竖线，得到 S:1 的残片
            String bizId = com.campus.graph.domain.GraphIds.businessIdOf(id);
            if (bizId != null && !bizId.isBlank()) {
                out.put(label, bizId);
            }
        }
        return out;
    }

    private Map<String, Object> toItem(GraphSnapshot snapshot, String globalId) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("globalId", globalId);
        item.put("nodeType", snapshot.getNodeTypeById().get(globalId));
        // 业务 id 由调用方从 globalId 剥出来，这里不再重复一份——两处各算一次迟早不一致。
        Map<String, Object> attrs = snapshot.getAttributes(globalId);
        item.put("props", attrs == null ? Map.of() : new LinkedHashMap<>(attrs));
        return item;
    }

    private GraphSnapshot loadOrFail() {
        /* 三场景图共存：传 null 会退化成「当前激活场景的标签」，
         * 目录只统计到 992/1792，企业 Employee / 医院 Patient 不在 byType 里，
         * 大屏「部门分布」查不到计数就整块空着。目录语义是「图里有什么」，必须跨场景。 */
        java.util.List<String> labels = sceneTypes == null ? null : sceneTypes.allSceneNodeLabels();
        java.util.List<String> edges = sceneTypes == null ? null : sceneTypes.allSceneRelationKeys();
        GraphSnapshot snapshot = graphStore.loadSnapshot(
                labels == null || labels.isEmpty() ? null : labels,
                edges == null || edges.isEmpty() ? null : edges,
                maxNodes());
        // 空图不当异常：回填时"图里没有节点"是合法状态（尚未灌图），
        // 抛错会让调用方以为服务坏了。调用方按 total=0 自行判断。
        log.debug("节点目录快照 nodes={} edges={}", snapshot.nodeCount(), snapshot.edgeCount());
        return snapshot;
    }

    private int maxNodes() {
        int configured = props.getQuery().getMaxNodes();
        return configured > 0 ? configured : 5000;
    }
}
