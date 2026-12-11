package com.campus.graph.algorithm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 标签传播社群发现（Label Propagation / LPA），用于"考研党 / 竞赛党 / 社交达人 / 沉默型"。
 *
 * <p>输入是全图的 <b>无向</b> 关系（TAKES ∪ JOINS ∪ ROOMMATE），
 * 每个节点初始标签为自身 id；每轮按邻居标签的加权众数更新，直到稳定或达到最大迭代次数。
 *
 * <p><b>可复现要求（关键）</b>：
 * <ul>
 *   <li>节点遍历顺序固定为输入顺序（由 seed 决定，见 {@link #shuffleBySeed}）；</li>
 *   <li>众数相同时按标签 id 字典序取最小者，而不是随机选择；</li>
 *   <li>不依赖 HashMap 的遍历顺序 —— 频次统计用 TreeMap。</li>
 * </ul>
 * 因此同一 seed + 同一输入必然得到同一结果。
 */
public final class LabelPropagationCalculator {

    private LabelPropagationCalculator() {
    }

    /**
     * @param snapshot      输入图
     * @param undirectedTypes 参与的无向关系类型（如 TAKES/JOINS/ROOMMATE）
     * @param maxIterations 最大迭代次数，架构规定 10
     * @param seed          遍历顺序的随机种子（配置 graph.algo.lpa-seed，默认 20260101）
     * @return nodeId -> 社群标签（即社群内代表节点 id）
     */
    public static Map<String, String> compute(GraphSnapshot snapshot, List<String> undirectedTypes,
                                              int maxIterations, long seed) {
        List<String> nodes = shuffleBySeed(snapshot.getNodeIds(), seed);
        Map<String, List<String>> adjacency = new LinkedHashMap<>();
        for (String id : nodes) {
            adjacency.put(id, new ArrayList<>());
        }
        for (GraphSnapshot.Edge e : snapshot.getEdges()) {
            if (!undirectedTypes.stream().anyMatch(t -> t.equalsIgnoreCase(e.type))) {
                continue;
            }
            if (!adjacency.containsKey(e.source) || !adjacency.containsKey(e.target)) {
                continue;
            }
            if (e.source.equals(e.target)) {
                continue;
            }
            adjacency.get(e.source).add(e.target);
            adjacency.get(e.target).add(e.source);
        }

        Map<String, String> label = new LinkedHashMap<>();
        for (String id : nodes) {
            label.put(id, id);
        }

        for (int it = 0; it < maxIterations; it++) {
            boolean changed = false;
            for (String id : nodes) {
                List<String> neighbors = adjacency.get(id);
                if (neighbors.isEmpty()) {
                    continue;
                }
                TreeMap<String, Integer> counter = new TreeMap<>();
                for (String nb : neighbors) {
                    counter.merge(label.get(nb), 1, Integer::sum);
                }
                int max = 0;
                String best = label.get(id);
                for (Map.Entry<String, Integer> e : counter.entrySet()) {
                    // TreeMap 保证按标签字典序升序，严格大于才替换 => 同频取字典序最小
                    if (e.getValue() > max) {
                        max = e.getValue();
                        best = e.getKey();
                    }
                }
                if (!best.equals(label.get(id))) {
                    label.put(id, best);
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }
        return label;
    }

    /**
     * 确定性洗牌：用线性同余发生器 + Fisher-Yates，结果只取决于 seed 与输入顺序。
     */
    public static List<String> shuffleBySeed(List<String> input, long seed) {
        List<String> list = new ArrayList<>(input);
        long state = seed == 0 ? 1L : seed;
        for (int i = list.size() - 1; i > 0; i--) {
            state = state * 6364136223846793005L + 1442695040888963407L;
            int j = (int) Math.floorMod(state >>> 17, i + 1L);
            String tmp = list.get(i);
            list.set(i, list.get(j));
            list.set(j, tmp);
        }
        return list;
    }

    /**
     * 把代表节点 id 映射成【粗粒度 k-means 风格】社群编号：
     * 社群按代表节点 id 升序编号 0..k-1，保证编号稳定。
     *
     * @return nodeId -> communityId
     */
    public static Map<String, Long> toCommunityIds(Map<String, String> labels) {
        TreeMap<String, Long> idOfLabel = new TreeMap<>();
        long next = 0;
        for (String label : labels.values()) {
            if (!idOfLabel.containsKey(label)) {
                idOfLabel.put(label, next++);
            }
        }
        Map<String, Long> out = new LinkedHashMap<>();
        labels.forEach((node, label) -> out.put(node, idOfLabel.get(label)));
        return out;
    }
}
