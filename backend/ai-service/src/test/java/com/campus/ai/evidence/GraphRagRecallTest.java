package com.campus.ai.evidence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * I-3 GraphRAG 召回层（§104 E2-4）。
 *
 * <p>三类性质必须钉住：
 * <ul>
 *   <li><b>阈值与 topK 真的生效</b>——低于阈值的候选不许进证据包；</li>
 *   <li><b>每个候选必须回溯证据</b>——回溯不到的候选要进 dropped 并写明原因，不许用候选元数据补一条假证据；</li>
 *   <li><b>策略按场景生效</b>——结构化场景即使是 VECTOR 查询也不该产出向量证据。</li>
 * </ul>
 */
class GraphRagRecallTest {

    private static EvidenceUnit unit(String refId, String summary) {
        return new EvidenceUnit(refId, EvidenceUnit.Kind.EVENT,
                Instant.parse("2026-11-25T10:00:00Z"),
                new EvidenceUnit.Window(Instant.parse("2026-11-20T00:00:00Z"),
                        Instant.parse("2026-11-25T00:00:00Z")),
                new EvidenceUnit.Subject("Student", "S:1"),
                summary, "asOf@2026-11-25T10:00:00Z", "occurredAt",
                "payload://evt/" + refId, true, false, Map.of("k", refId));
    }

    // ------------------------------------------------------------ 向量索引基本性质

    @Test
    @DisplayName("余弦排序：查询向量最接近的候选排在首位，且分数落在 [-1,1]")
    void ranksByCosineSimilarity() {
        VectorIndex idx = new VectorIndex();
        idx.put("E1", new double[]{1, 0, 0}, Map.of());
        idx.put("E2", new double[]{0.9, 0.1, 0}, Map.of());
        idx.put("E3", new double[]{0, 1, 0}, Map.of());

        List<VectorIndex.Hit> hits = idx.search(new double[]{1, 0, 0}, 3, -1d);

        assertEquals(List.of("E1", "E2", "E3"), hits.stream().map(VectorIndex.Hit::refId).toList());
        assertEquals(1.0d, hits.get(0).score(), 1e-9);
        assertEquals(0.0d, hits.get(2).score(), 1e-9);
    }

    @Test
    @DisplayName("模长不影响排序：同一方向的长短向量应同分（余弦而非点积）")
    void normalizesMagnitude() {
        VectorIndex idx = new VectorIndex();
        idx.put("long", new double[]{10, 0}, Map.of());
        idx.put("short", new double[]{1, 0}, Map.of());

        List<VectorIndex.Hit> hits = idx.search(new double[]{1, 0}, 2, -1d);

        assertEquals(hits.get(0).score(), hits.get(1).score(), 1e-12);
        // 同分按 refId 字典序，保证两次召回顺序一致
        assertEquals("long", hits.get(0).refId());
        assertEquals("short", hits.get(1).refId());
    }

    @Test
    @DisplayName("minScore 真拦：低于阈值的候选不返回")
    void filtersByMinScore() {
        VectorIndex idx = new VectorIndex();
        idx.put("near", new double[]{1, 0}, Map.of());
        idx.put("far", new double[]{0, 1}, Map.of());

        List<VectorIndex.Hit> hits = idx.search(new double[]{1, 0}, 10, 0.5d);

        assertEquals(1, hits.size());
        assertEquals("near", hits.get(0).refId());
    }

    @Test
    @DisplayName("topK 真截断：候选多于 topK 时只返回分数最高的 topK 条")
    void truncatesToTopK() {
        VectorIndex idx = new VectorIndex();
        for (int i = 0; i < 5; i++) {
            idx.put("E" + i, new double[]{1, i * 0.1d}, Map.of());
        }

        List<VectorIndex.Hit> hits = idx.search(new double[]{1, 0}, 2, -1d);

        assertEquals(2, hits.size());
        assertEquals("E0", hits.get(0).refId());
    }

    @Test
    @DisplayName("零向量拒绝入库、维数不一致报错：这两种静默算错比报错更糟")
    void rejectsDegenerateVectors() {
        VectorIndex idx = new VectorIndex();
        assertThrows(IllegalArgumentException.class, () -> idx.put("z", new double[]{0, 0}, Map.of()));

        idx.put("ok", new double[]{1, 0}, Map.of());
        assertThrows(IllegalArgumentException.class, () -> idx.search(new double[]{1, 0, 0}, 3, -1d));
    }

    @Test
    @DisplayName("空查询返回空结果而不是抛异常：上游没给向量时属正常路径")
    void emptyQueryReturnsEmpty() {
        VectorIndex idx = new VectorIndex();
        idx.put("E1", new double[]{1, 0}, Map.of());

        assertTrue(idx.search(new double[]{0, 0}, 5, -1d).isEmpty());
    }

    // ------------------------------------------------------------ 策略按场景生效

    @Test
    @DisplayName("默认策略不走向量：结构化场景不看查询向量")
    void defaultPolicyIsStructuredOnly() {
        RetrievalPolicy p = RetrievalPolicy.defaults();

        assertEquals(RetrievalPolicy.Strategy.STRUCTURED_ONLY, p.strategy());
        assertFalse(p.usesVector());
    }

    @Test
    @DisplayName("场景配置解析：文本密集场景开 HYBRID，结构化场景留结构化")
    void parsesSceneConfig() {
        RetrievalPolicy.ParseResult hybrid = RetrievalPolicy.parseWithIssues(
                Map.of("retrieval.strategy", "hybrid", "retrieval.topK", "12", "retrieval.minScore", "0.5"));
        assertEquals(RetrievalPolicy.Strategy.HYBRID, hybrid.policy().strategy());
        assertEquals(12, hybrid.policy().topK());
        assertEquals(0.5d, hybrid.policy().minScore(), 1e-9);
        assertTrue(hybrid.issues().isEmpty());

        RetrievalPolicy.ParseResult structured = RetrievalPolicy.parseWithIssues(
                Map.of("retrieval.strategy", "structured_only"));
        assertFalse(structured.policy().usesVector());
    }

    @Test
    @DisplayName("配置写错不吞：回落默认值同时留下问题清单")
    void reportsConfigIssues() {
        RetrievalPolicy.ParseResult r = RetrievalPolicy.parseWithIssues(Map.of(
                "retrieval.strategy", "VECTORISH",
                "retrieval.topK", "0",
                "retrieval.minScore", "abc"));

        assertEquals(RetrievalPolicy.Strategy.STRUCTURED_ONLY, r.policy().strategy());
        assertEquals(RetrievalPolicy.DEFAULT_TOP_K, r.policy().topK());
        assertEquals(3, r.issues().size(), "三项都写错就该报三条，不能只报第一条");
    }

    // ------------------------------------------------------------ 候选 → 证据回溯

    @Test
    @DisplayName("每个候选回溯到 EvidenceUnit；回溯不到的被丢弃并写明原因")
    void eachCandidateBacktracksToEvidence() {
        VectorIndex idx = new VectorIndex();
        idx.put("E1", new double[]{1, 0}, Map.of());
        idx.put("E2", new double[]{0.9, 0.1}, Map.of());

        EvidenceRecallService svc = new EvidenceRecallService(idx);
        EvidenceRecallService.RecallOutcome out = svc.recall(new double[]{1, 0},
                new RetrievalPolicy(RetrievalPolicy.Strategy.HYBRID, 5, 0.0d),
                refId -> "E1".equals(refId) ? unit("E1", "TAKES 边新增 2 条") : null);

        assertEquals(1, out.evidences().size());
        assertEquals("E1", out.evidences().get(0).refId());
        assertEquals("payload://evt/E1", out.evidences().get(0).payloadRef(), "证据必须带原文句柄");
        assertEquals(1, out.dropped().size());
        assertEquals("E2", out.dropped().get(0).refId());
        assertEquals("回溯不到证据单元", out.dropped().get(0).reason());
        assertFalse(out.unsupported());
    }

    @Test
    @DisplayName("结构化策略下即便给了查询向量也不产出向量证据：不伪造超纲返回")
    void structuredPolicySkipsVector() {
        VectorIndex idx = new VectorIndex();
        idx.put("E1", new double[]{1, 0}, Map.of());

        EvidenceRecallService.RecallOutcome out = new EvidenceRecallService(idx)
                .recall(new double[]{1, 0}, RetrievalPolicy.structuredOnly(), refId -> unit(refId, "x"));

        assertTrue(out.evidences().isEmpty());
        assertTrue(out.unsupported());
        assertEquals(0, out.candidateCount());
    }

    @Test
    @DisplayName("全部回溯失败时 unsupported=true：前端要能显示'本回答未引用证据'")
    void allDroppedMarksUnsupported() {
        VectorIndex idx = new VectorIndex();
        idx.put("E1", new double[]{1, 0}, Map.of());

        EvidenceRecallService.RecallOutcome out = new EvidenceRecallService(idx)
                .recall(new double[]{1, 0}, new RetrievalPolicy(RetrievalPolicy.Strategy.HYBRID, 5, 0.0d),
                        refId -> null);

        assertTrue(out.unsupported());
        assertEquals(1, out.dropped().size());
        assertNotNull(out.dropped().get(0).reason());
    }
}
