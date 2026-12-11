package com.campus.ai.evidence;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内存向量索引（§104 E2-4 的召回层）。
 *
 * <h3>为什么先给内存实现而不是直接绑 pgvector</h3>
 * 检索形态（topK、阈值、是否叠结构化）是这一轮要定的口径，存储只是口径的下游。
 * 把召回算法先做成纯函数式的内存实现，口径就能被单测逐条钉住；
 * pgvector 的存取是同一个 {@link #search} 契约的另一实现，换存储不改口径。
 * 表结构在 deploy/db/02-schema-postgres.sql（graph_node_embedding / evidence_unit）已经就位。
 *
 * <h3>相似度为什么用余弦</h3>
 * 向量由 Ollama embedding 出，模长随文本长度变化，点积会把"长文本"顶上去；
 * 余弦只看方向，与"语义相近"这件事对齐。索引里统一存归一化后的向量，
 * 于是余弦退化成点积——这是 recall 路径上唯一的数值假设，写在这里免得下游各算一遍。
 */
public class VectorIndex {

    /** 一条可召回的嵌入记录。 */
    public record Entry(String refId, double[] vector, Map<String, Object> meta) {
        public Entry {
            if (refId == null || refId.isBlank()) {
                throw new IllegalArgumentException("refId 不能为空：召回结果必须能回溯到证据单元");
            }
        }
    }

    /** 一条召回结果。{@code score} 是余弦相似度，落在 [-1,1]。 */
    public record Hit(String refId, double score, Map<String, Object> meta) {
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();

    /** 写入或覆盖一条向量。零向量拒绝：归一化后无方向，参与排序只会污染 topK。 */
    public void put(String refId, double[] vector, Map<String, Object> meta) {
        double norm = norm(vector);
        if (norm == 0d) {
            throw new IllegalArgumentException("零向量不可入库: " + refId + "（无方向，归一化后不参与排序）");
        }
        double[] normalized = new double[vector.length];
        for (int i = 0; i < vector.length; i++) {
            normalized[i] = vector[i] / norm;
        }
        entries.put(refId, new Entry(refId, normalized, meta == null ? Map.of() : Map.copyOf(meta)));
    }

    public int size() {
        return entries.size();
    }

    public void clear() {
        entries.clear();
    }

    /**
     * 召回 topK 候选。
     *
     * <p>三条必须成立的性质：分数低于 {@code minScore} 的不返回（弱相关不进证据包）；
     * 维数不一致的直接抛错而不是补零（补零算出的相似度没有语义，静默算错比报错更糟）；
     * 同分时按 refId 字典序，保证同一数据集两次召回顺序一致。
     */
    public List<Hit> search(double[] query, int topK, double minScore) {
        if (query == null || query.length == 0) {
            throw new IllegalArgumentException("查询向量不能为空");
        }
        double qNorm = norm(query);
        if (qNorm == 0d) {
            return List.of();
        }
        double[] q = new double[query.length];
        for (int i = 0; i < query.length; i++) {
            q[i] = query[i] / qNorm;
        }
        List<Hit> hits = new ArrayList<>();
        for (Entry e : entries.values()) {
            if (e.vector().length != q.length) {
                throw new IllegalArgumentException("向量维数不一致: " + e.refId()
                        + " 是 " + e.vector().length + " 维，查询是 " + q.length + " 维");
            }
            double score = 0d;
            for (int i = 0; i < q.length; i++) {
                score += q[i] * e.vector()[i];
            }
            if (score < minScore) {
                continue;
            }
            hits.add(new Hit(e.refId(), score, e.meta()));
        }
        Comparator<Hit> order = Comparator.comparingDouble(Hit::score).reversed()
                .thenComparing(Hit::refId);
        hits.sort(order);
        return hits.size() > topK ? new ArrayList<>(hits.subList(0, topK)) : hits;
    }

    private static double norm(double[] v) {
        if (v == null) {
            return 0d;
        }
        double sum = 0d;
        for (double x : v) {
            sum += x * x;
        }
        return Math.sqrt(sum);
    }
}
