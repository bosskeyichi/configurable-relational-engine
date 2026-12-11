package com.campus.graph.algorithm;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * PageRank（同步迭代），用于"课程/社团影响力"与"接单者信誉传播"。
 *
 * <p>与 Spark GraphX {@code graph.pageRank(tol, resetProb)} 语义一致：
 * <pre>
 *   PR(p) = (1 - d) / N + d * Σ_{q -> p} PR(q) / outDegree(q)
 * </pre>
 * 其中 {@code d = 1 - resetProb}（GraphX 的 resetProb 即阻尼系数 0.85）。
 *
 * <p><b>可复现</b>：节点按输入顺序编号、按数值排名（分数相同按 id 升序），
 * 迭代次数固定，不做任何随机化。
 *
 * <p>带权重载把每条出边的贡献乘上该边的权重（1 为满额），权重恒为 1 时与等权完全相同，
 * 因此既有调用点的结果一个字节都不变（有回归用例锁住）。
 */
public final class PageRankCalculator {

    private PageRankCalculator() {
    }

    /**
     * @param snapshot  输入图
     * @param edgeType  参与计算的边类型（TAKES / JOINS / ACCEPTS）
     * @param damping   阻尼系数，架构规定 0.85
     * @param iterations 迭代次数，架构规定 20
     * @param tolerance 收敛阈值，两轮最大变化小于该值即提前结束
     * @return nodeId -> PageRank 值（已归一化，总和为 1）
     */
    public static Map<String, Double> compute(GraphSnapshot snapshot,
                                              String edgeType,
                                              double damping,
                                              int iterations,
                                              double tolerance) {
        return compute(snapshot, edgeType, damping, iterations, tolerance, null);
    }

    /**
     * 带边权的 PageRank：权重是<b>乘子</b>而不是份额。
     *
     * <p>分摊式 {@code pr * w / Σw} 在这里不成立：同一任务的所有出边权重相等（都是该任务的评价分），
     * 归一之后权重被彻底抵消，低分与满分算出同一个结果——那等于没实现"低分履约传播更少"。
     * 因此这里按 {@code pr * w / outDegree} 分：权重 1 为满额，0.2 只传出去两成。
     * 代价是每轮总质量不再严格守恒，由末尾的归一化补回来；相对排序保留折减效果。
     *
     * <p>{@code edgeWeights} 为 null 时退化为等权，结果与四参版本逐位相同——
     * 既有调用点（图谱影响力）行为零变化，这是加这个重载的前提。
     *
     * <p>键用 {@code source + "|" + target}：同一对端点在快照里可能出现多段历史，
     * 用边下标当键会让调用方被迫知道快照内部的顺序，跨实现不可复现。
     *
     * @param edgeWeights 边权（非负），缺键按 1.0；null 表示全部等权
     */
    public static Map<String, Double> compute(GraphSnapshot snapshot,
                                              String edgeType,
                                              double damping,
                                              int iterations,
                                              double tolerance,
                                              Map<String, Double> edgeWeights) {
        List<String> nodes = snapshot.getNodeIds();
        int n = nodes.size();
        Map<String, Double> result = new LinkedHashMap<>();
        if (n == 0) {
            return result;
        }
        Map<String, Integer> index = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            index.put(nodes.get(i), i);
        }
        // 出边邻接表：targets 与 weights 一一对应，权重在这里定下来，传播时不再回查
        List<List<Integer>> out = new ArrayList<>(n);
        List<List<Double>> outWeights = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(new ArrayList<>());
            outWeights.add(new ArrayList<>());
        }
        int[] outDegree = new int[n];
        for (GraphSnapshot.Edge e : snapshot.getEdges()) {
            if (edgeType != null && !e.type.equalsIgnoreCase(edgeType)) {
                continue;
            }
            Integer s = index.get(e.source);
            Integer t = index.get(e.target);
            if (s == null || t == null || s.intValue() == t.intValue()) {
                continue;
            }
            double w = weightOf(edgeWeights, e);
            if (w <= 0d) {
                continue;
            }
            out.get(s).add(t);
            outWeights.get(s).add(w);
            outDegree[s]++;
        }

        double init = 1.0 / n;
        double[] pr = new double[n];
        for (int i = 0; i < n; i++) {
            pr[i] = init;
        }
        double base = (1.0 - damping) / n;
        for (int it = 0; it < iterations; it++) {
            double[] next = new double[n];
            // 悬挂节点（没有出边）把权重均分给全图，等价于 GraphX 的处理
            double danglingMass = 0.0;
            for (int i = 0; i < n; i++) {
                if (outDegree[i] == 0) {
                    danglingMass += pr[i];
                }
            }
            double danglingShare = danglingMass / n;
            for (int i = 0; i < n; i++) {
                next[i] = base + damping * danglingShare;
            }
            for (int i = 0; i < n; i++) {
                if (outDegree[i] == 0) {
                    continue;
                }
                double budget = damping * pr[i] / outDegree[i];
                List<Integer> targets = out.get(i);
                List<Double> weights = outWeights.get(i);
                for (int k = 0; k < targets.size(); k++) {
                    next[targets.get(k)] += budget * weights.get(k);
                }
            }
            double delta = 0.0;
            for (int i = 0; i < n; i++) {
                delta = Math.max(delta, Math.abs(next[i] - pr[i]));
            }
            pr = next;
            if (delta < tolerance) {
                break;
            }
        }

        double sum = 0.0;
        for (double v : pr) {
            sum += v;
        }
        for (int i = 0; i < n; i++) {
            // 归一化，避免浮点漂移导致总和不为 1
            result.put(nodes.get(i), sum > 0 ? pr[i] / sum : 0.0);
        }
        // 按分数降序、id 升序，保证同分时顺序稳定（可复现）
        List<Map.Entry<String, Double>> entries = new ArrayList<>(result.entrySet());
        entries.sort(Comparator.<Map.Entry<String, Double>>comparingDouble(Map.Entry::getValue).reversed()
                .thenComparing(Map.Entry::getKey));
        Map<String, Double> sorted = new LinkedHashMap<>();
        for (Map.Entry<String, Double> e : entries) {
            sorted.put(e.getKey(), e.getValue());
        }
        return sorted;
    }

    /**
     * 取一条边的权重。
     *
     * <p>优先级：外部传入的 edgeWeights 映射 &gt; 边自带的 weight &gt; 等权 1.0。
     * 保留映射是为了兼容既有调用方（它们用 source|target 键显式覆盖权重）；
     * 新增边自带权重是为了让场景配置里的 GUARANTEES 这类字段能真正进算法，
     * 不必再由调用方另建一份映射——那份映射以前根本没人建，所以一直是等权。
     *
     * <p>负数当 0（配置写错不该变成负权重）。
     */
    private static double weightOf(Map<String, Double> edgeWeights, GraphSnapshot.Edge e) {
        if (edgeWeights != null) {
            Double w = edgeWeights.get(e.source + "|" + e.target);
            if (w != null) {
                return Math.max(0d, w);
            }
        }
        return Double.isFinite(e.weight) && e.weight >= 0 ? e.weight : 1d;
    }

    /**
     * 便捷重载：只对指定节点类型输出排名（例如只看 COURSE）。
     */
    public static Map<String, Double> computeForType(GraphSnapshot snapshot, String edgeType,
                                                     String targetNodeType, double damping,
                                                     int iterations, double tolerance) {
        Map<String, Double> all = compute(snapshot, edgeType, damping, iterations, tolerance);
        Map<String, Double> filtered = new LinkedHashMap<>();
        all.forEach((id, v) -> {
            if (snapshot.getNodeTypeById().getOrDefault(id, "").equalsIgnoreCase(targetNodeType)) {
                filtered.put(id, v);
            }
        });
        return filtered;
    }
}
