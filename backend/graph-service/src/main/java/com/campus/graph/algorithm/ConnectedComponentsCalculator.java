package com.campus.graph.algorithm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 连通分量（Weakly Connected Components），用于"跨专业选课关联路径"。
 *
 * <p>架构 §6.2 规定只取 {@code TAKES} 边；这里仍按无向处理（弱连通），
 * 与 GraphX {@code graph.connectedComponents()} 的语义一致。
 *
 * <p>实现为大图友好的并查集（Union-Find），路径压缩 + 按秩合并，O(E·α(V))。
 * componentId 分配规则：按每个分量的最小节点 id 升序编号，<b>完全可复现</b>。
 */
public final class ConnectedComponentsCalculator {

    private ConnectedComponentsCalculator() {
    }

    public static Map<String, Long> compute(GraphSnapshot snapshot, String edgeType) {
        List<String> nodes = snapshot.getNodeIds();
        Map<String, Integer> index = new LinkedHashMap<>();
        for (int i = 0; i < nodes.size(); i++) {
            index.put(nodes.get(i), i);
        }
        int n = nodes.size();
        int[] parent = new int[n];
        int[] rank = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        for (GraphSnapshot.Edge e : snapshot.getEdges()) {
            if (edgeType != null && !e.type.equalsIgnoreCase(edgeType)) {
                continue;
            }
            Integer a = index.get(e.source);
            Integer b = index.get(e.target);
            if (a == null || b == null) {
                continue;
            }
            union(parent, rank, a, b);
        }
        // root -> 该 root 下的最小节点 id（决定编号顺序）
        Map<Integer, String> rootMinId = new TreeMap<>();
        for (int i = 0; i < n; i++) {
            int r = find(parent, i);
            String id = nodes.get(i);
            String cur = rootMinId.get(r);
            if (cur == null || id.compareTo(cur) < 0) {
                rootMinId.put(r, id);
            }
        }
        List<Map.Entry<Integer, String>> ordered = new ArrayList<>(rootMinId.entrySet());
        // 按最小节点 id 升序编号，保证不同次运行结果一致
        Map<String, Integer> rootOrder = new TreeMap<>();
        ordered.sort((x, y) -> x.getValue().compareTo(y.getValue()));
        int nextId = 0;
        for (Map.Entry<Integer, String> e : ordered) {
            rootOrder.put(e.getValue(), nextId++);
        }
        Map<String, Long> out = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            int r = find(parent, i);
            out.put(nodes.get(i), (long) rootOrder.get(rootMinId.get(r)));
        }
        return out;
    }

    /** 统计每个分量包含的院系数（用于"只存跨院系组件"的过滤规则，架构 §6.2） */
    public static Map<Long, Integer> distinctDeptCount(Map<String, Long> componentOf,
                                                       Map<String, String> deptOfNode) {
        Map<Long, java.util.Set<String>> sets = new TreeMap<>();
        componentOf.forEach((node, cid) -> {
            String dept = deptOfNode.get(node);
            if (dept == null) {
                return;
            }
            sets.computeIfAbsent(cid, k -> new java.util.TreeSet<>()).add(dept);
        });
        Map<Long, Integer> out = new TreeMap<>();
        sets.forEach((cid, s) -> out.put(cid, s.size()));
        return out;
    }

    private static int find(int[] parent, int x) {
        int root = x;
        while (parent[root] != root) {
            root = parent[root];
        }
        // 路径压缩
        int cur = x;
        while (parent[cur] != root) {
            int next = parent[cur];
            parent[cur] = root;
            cur = next;
        }
        return root;
    }

    private static void union(int[] parent, int[] rank, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra == rb) {
            return;
        }
        if (rank[ra] < rank[rb]) {
            parent[ra] = rb;
        } else if (rank[ra] > rank[rb]) {
            parent[rb] = ra;
        } else {
            parent[rb] = ra;
            rank[ra]++;
        }
    }
}
