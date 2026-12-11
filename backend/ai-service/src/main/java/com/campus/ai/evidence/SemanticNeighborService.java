package com.campus.ai.evidence;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 语义邻居召回（§104 E2-4 附加①："找和张三兴趣相似的同学"）。
 *
 * <h3>为什么语义邻居和证据召回要分成两个入口</h3>
 * 两者共享"余弦 topK"这个机制，但产出语义完全不同：证据召回要的是<b>可引用的事实</b>
 * （必须回溯 EvidenceUnit，回溯不到就丢），语义邻居要的是<b>候选对象</b>
 * （它本来就不是证据，只需要说明"像在哪"）。混成一个方法会逼着邻居去凑证据，
 * 于是"相似的同学"变成一条伪造的证据条目——这正是不能做的事。
 *
 * <h3>为什么必须能排除自己</h3>
 * 查询向量往往就是某个节点自己的向量，不过滤的话 top1 永远是它自己（相似度 1.0）。
 * 表面上"召回了一条最相似的"，实际那条是自己的回声，对"找相似的人"毫无信息量。
 *
 * <h3>为什么不返回"相似度百分比"</h3>
 * 余弦 0.6 不意味着"60% 相似"，那是把线性量当比例用。这里只给分数，
 * 展示时由前端按档位说"很像 / 有点像"，不编一个不存在的百分比。
 */
public class SemanticNeighborService {

    /** 一条语义邻居。 */
    public record Neighbor(String refId, String subjectType, String subjectId, double score,
                           Map<String, Object> meta) {
    }

    private final VectorIndex index;

    public SemanticNeighborService(VectorIndex index) {
        this.index = index;
    }

    /** 登记一个节点的语义向量。 */
    public void register(String refId, String subjectType, String subjectId, double[] vector,
                         Map<String, Object> meta) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (meta != null) {
            merged.putAll(meta);
        }
        merged.put("subjectType", subjectType);
        merged.put("subjectId", subjectId);
        index.put(refId, vector, merged);
    }

    public int size() {
        return index.size();
    }

    /**
     * 找语义邻居。
     *
     * @param query     查询向量
     * @param exclude   要排除的 refId（通常是查询对象自己）；可为空
     * @param topK      最多返回几条
     * @param minScore  相似度下限
     */
    public List<Neighbor> neighbors(double[] query, Set<String> exclude, int topK, double minScore) {
        int want = topK;
        Set<String> skip = exclude == null ? Set.of() : new HashSet<>(exclude);
        if (!skip.isEmpty()) {
            // 多取几条再过滤：否则 exclude 命中 topK 里的元素后，返回数量会莫名少一条。
            want = topK + skip.size();
        }
        List<VectorIndex.Hit> hits = index.search(query, want, minScore);
        List<Neighbor> out = new ArrayList<>();
        for (VectorIndex.Hit h : hits) {
            if (skip.contains(h.refId())) {
                continue;
            }
            if (out.size() >= topK) {
                break;
            }
            Map<String, Object> meta = h.meta() == null ? Map.of() : h.meta();
            out.add(new Neighbor(h.refId(),
                    String.valueOf(meta.getOrDefault("subjectType", "")),
                    String.valueOf(meta.getOrDefault("subjectId", "")),
                    h.score(), meta));
        }
        return out;
    }

    /** 便捷重载：单个排除项。 */
    public List<Neighbor> neighbors(double[] query, String excludeRefId, int topK, double minScore) {
        return neighbors(query, excludeRefId == null ? Set.of() : Set.of(excludeRefId), topK, minScore);
    }

    /**
     * 按主体类型分组，供前端分栏展示。
     *
     * <p>分组键用 subjectType 而不是 refId 前缀：前缀是存储命名的实现细节，
     * 一旦改编码方式分组就全乱；类型是业务概念，稳定。
     */
    public Map<String, List<Neighbor>> groupByType(List<Neighbor> neighbors) {
        Map<String, List<Neighbor>> grouped = new LinkedHashMap<>();
        List<Neighbor> sorted = new ArrayList<>(neighbors == null ? List.<Neighbor>of() : neighbors);
        sorted.sort(Comparator.comparingDouble(Neighbor::score).reversed()
                .thenComparing(Neighbor::refId));
        for (Neighbor n : sorted) {
            String type = n.subjectType() == null || n.subjectType().isBlank() ? "Unknown" : n.subjectType();
            grouped.computeIfAbsent(type, k -> new ArrayList<>()).add(n);
        }
        return grouped;
    }
}
