package com.campus.graph.service;

import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.algorithm.PageRankCalculator;
import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.RelationTypeRef;
import com.campus.graph.dto.ReputationBoardVO;
import com.campus.graph.dto.ReputationVO;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.match.ReputationWeights;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 信誉传播测试，对应用例 R-01 ~ R-08（docs/第四轮设计与候选落实.md §1.6）。
 *
 * <p>数据用 service-dispatch 真实场景配置的类型目录构造：信誉实现按配置里的标签与前缀取数，
 * 用枚举造数据会绕开这条链路，测出来的和线上不是一回事。
 */
class ReputationServiceTest {

    private InMemoryGraphStore store;
    private ReputationService service;
    private GraphTypeCatalog catalog;
    private GraphTypeRef workerType;
    private GraphTypeRef taskType;
    private GraphTypeRef requesterType;

    @BeforeEach
    void setUp() {
        GraphSceneTypes sceneTypes = new GraphSceneTypes(engineRoot().toString(), "service-dispatch");
        sceneTypes.init();
        catalog = sceneTypes.catalog();
        store = new InMemoryGraphStore();
        store.setCatalog(catalog);
        service = new ReputationService(store, sceneTypes, new GraphProperties());
        workerType = catalog.byLabel("Worker").orElseThrow();
        taskType = catalog.byLabel("Task").orElseThrow();
        requesterType = catalog.byLabel("Requester").orElseThrow();
    }

    private static Path engineRoot() {
        for (String candidate : List.of("config/engine", "../config/engine", "../../config/engine")) {
            Path path = Path.of(candidate);
            if (Files.isRegularFile(path.resolve("scene.schema.json"))) {
                return path.toAbsolutePath();
            }
        }
        throw new IllegalStateException("找不到 config/engine");
    }

    // ---------------------------------------------------------------- 造数据

    private void worker(String id, String name) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("name", name);
        store.upsertNode(workerType, id, props);
    }

    private void requester(String id) {
        store.upsertNode(requesterType, id, Map.of("name", "需求方" + id));
    }

    /** 任务带状态与评价分；status 为空表示存量数据没有状态，按未完成处理。 */
    private void task(String id, String status, Double rating) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("name", "任务" + id);
        if (status != null) {
            props.put("status", status);
        }
        if (rating != null) {
            props.put("ratingScore", rating);
        }
        store.upsertNode(taskType, id, props);
    }

    private void publishes(String requesterId, String taskId) {
        store.upsertEdge(requesterType, requesterId, relation("PUBLISHES"), taskId, null);
    }

    private void accepts(String workerId, String taskId) {
        store.upsertEdge(workerType, workerId, relation("ACCEPTS"), taskId, null);
    }

    private RelationTypeRef relation(String key) {
        return catalog.relation(key).orElseThrow();
    }

    private ReputationVO byId(List<ReputationVO> all, String gid) {
        return all.stream().filter(v -> v.getWorkerId().equals(gid)).findFirst()
                .orElseThrow(() -> new AssertionError("没有 " + gid + "："
                        + all.stream().map(ReputationVO::getWorkerId).toList()));
    }

    // ---------------------------------------------------------------- R-01 ~ R-08

    @Test
    @DisplayName("R-01 传播方向：分给 worker 而非 task，边反转生效")
    void propagatesToWorkerNotTask() {
        requester("1");
        task("1", "completed", 1.0);
        publishes("1", "1");
        worker("3001", "甲");
        accepts("3001", "1");

        ReputationBoardVO board = service.rank(10);
        ReputationVO vo = board.getItems().get(0);
        assertEquals("WK:3001", vo.getWorkerId());
        assertTrue(vo.getPagerank() > 0d, "接单者必须拿到分，边反转没生效这里就是 0");
        assertTrue(board.getItems().stream().noneMatch(v -> v.getWorkerId().startsWith("TK:")),
                "任务节点没有信誉语义，不该出现在榜单里");
    }

    @Test
    @DisplayName("R-02 同一任务多段历史：每段各计一次但被任务出度均分，不放大")
    void multipleSegmentsDoNotInflate() {
        requester("1");
        task("1", "completed", 1.0);
        publishes("1", "1");
        worker("3001", "甲");
        worker("3002", "乙");
        accepts("3001", "1");
        accepts("3002", "1");

        List<ReputationVO> all = service.computeAll();
        assertEquals(byId(all, "WK:3001").getPagerank(), byId(all, "WK:3002").getPagerank(), 1e-9,
                "同一任务的两个接单者应按出度平分，而不是各自拿满分");
    }

    @Test
    @DisplayName("R-03 未完成状态不计入：published/accepted 的段不计")
    void unfinishedTasksExcluded() {
        requester("1");
        task("1", "published", 1.0);
        task("2", "accepted", 1.0);
        publishes("1", "1");
        publishes("1", "2");
        worker("3001", "甲");
        accepts("3001", "1");
        accepts("3001", "2");

        ReputationVO vo = service.one("WK:3001");
        assertEquals(0, vo.getEvidenceCount(), "未完成的接单段不该计入证据");
        assertEquals(ReputationWeights.PRIOR, vo.getReputation(), 1e-9);
        assertTrue(vo.isColdStart());
    }

    @Test
    @DisplayName("R-04 同 requester-worker 对去重：重复对只保留最近一段")
    void dedupesRequesterWorkerPair() {
        requester("1");
        worker("3001", "甲");
        // 同一需求方的三个任务都完成，只能算一条证据
        for (String t : List.of("1", "2", "3")) {
            task(t, "completed", 1.0);
            publishes("1", t);
            accepts("3001", t);
        }

        assertEquals(1, service.one("WK:3001").getEvidenceCount(),
                "同一需求方反复找同一个人不能一直涨分");
    }

    @Test
    @DisplayName("R-05 低分履约折减：边权按任务评价分取值，低分边权重更小")
    void lowRatingReducesPropagation() {
        worker("3001", "甲");
        requester("1");
        requester("2");
        task("1", "completed", 1.0);
        task("2", "completed", 0.2);
        publishes("1", "1");
        publishes("2", "2");
        accepts("3001", "1");
        accepts("3001", "2");

        // 直接核对反转图的边权：PageRank 会按出边权重归一，出度为 1 时权重被自身抵消，
        // 只看最终分数无法证明"权重取的是评价分而不是恒为 1"。
        Map<String, ReputationService.Acceptance> latest = collectAcceptances();
        ReputationService.Reversed reversed = service.buildReversed(rawSnapshot(), attrsSnapshot(), latest);
        assertEquals(1.0, reversed.edgeWeights().get("TK:1|WK:3001"), 1e-9, "满分任务边权为 1.0");
        assertEquals(0.2, reversed.edgeWeights().get("TK:2|WK:3001"), 1e-9, "低分任务边权按评价分折减");
        assertEquals(2, reversed.segmentCount(), "两个不同需求方的任务各算一条证据");

        // 低分任务不再把整份额度给同一个人：甲拿到 1.0 那半份，而不是两份等权
        double withLowRating = byId(service.computeAll(), "WK:3001").getPagerank();
        store.upsertNode(taskType, "2", Map.of("ratingScore", 1.0));
        double allFull = byId(service.computeAll(), "WK:3001").getPagerank();
        assertTrue(withLowRating < allFull,
                "把低分任务改成满分后传播分应上升：" + withLowRating + " 应小于 " + allFull);
    }

    /** 供 R-05 直接核对反转图：复刻服务里"收集有效接单段"的入参形状。 */
    private Map<String, ReputationService.Acceptance> collectAcceptances() {
        Map<String, ReputationService.Acceptance> latest = new LinkedHashMap<>();
        latest.put("RQ:1|WK:3001", new ReputationService.Acceptance("TK:1", "WK:3001", 1.0));
        latest.put("RQ:2|WK:3001", new ReputationService.Acceptance("TK:2", "WK:3001", 0.2));
        return latest;
    }

    private com.campus.graph.algorithm.GraphSnapshot rawSnapshot() {
        com.campus.graph.algorithm.GraphSnapshot snapshot = new com.campus.graph.algorithm.GraphSnapshot();
        snapshot.addNode("WK:3001", "Worker");
        snapshot.addNode("TK:1", "Task");
        snapshot.addNode("TK:2", "Task");
        return snapshot;
    }

    private Map<String, Map<String, Object>> attrsSnapshot() {
        Map<String, Map<String, Object>> attrs = new LinkedHashMap<>();
        attrs.put("WK:3001", Map.of("name", "甲"));
        attrs.put("TK:1", Map.of("status", "completed", "ratingScore", 1.0));
        attrs.put("TK:2", Map.of("status", "completed", "ratingScore", 0.2));
        return attrs;
    }

    @Test
    @DisplayName("R-06 新接单者冷启动：evidenceCount=0 时 reputation=0.5，coldStart=true")
    void coldStartKeepsNeutralPrior() {
        requester("1");
        task("1", "completed", 1.0);
        publishes("1", "1");
        worker("3001", "有履约");
        worker("3009", "新人");
        accepts("3001", "1");

        ReputationVO rookie = service.one("WK:3009");
        assertEquals(0, rookie.getEvidenceCount());
        assertEquals(ReputationWeights.PRIOR, rookie.getReputation(), 1e-9);
        assertEquals(0.5, rookie.getReputation(), 1e-9);
        assertTrue(rookie.isColdStart(), "0 条证据必须标记冷启动，否则 0.5 看起来像真实评价");

        // 只有 1 条证据时仍算冷启动：阈值是 3，样本不够就还没到能按传播分排的程度
        ReputationVO oneEvidence = service.one("WK:3001");
        assertEquals(1, oneEvidence.getEvidenceCount());
        assertTrue(oneEvidence.isColdStart());
        assertTrue(oneEvidence.getReputation() > ReputationWeights.PRIOR,
                "有 1 条有效履约应比纯先验略高，否则接了单等于白接");
    }

    @Test
    @DisplayName("R-07 证据饱和：evidenceCount>=3 时 alpha=1，等于归一化 PageRank")
    void saturatedEvidenceEqualsNormalizedPagerank() {
        worker("3001", "三条证据");
        worker("3002", "零证据");
        for (String t : List.of("1", "2", "3")) {
            requester(t);
            task(t, "completed", 1.0);
            publishes(t, t);
            accepts("3001", t);
        }

        List<ReputationVO> all = service.computeAll();
        ReputationVO vo = byId(all, "WK:3001");
        assertEquals(3, vo.getEvidenceCount());
        // 只有一个人有分时，归一化 PageRank 恰好是 1.0，alpha=1 让它原样输出
        assertEquals(1.0, vo.getReputation(), 1e-9);
        assertFalse(vo.isColdStart());
        assertEquals(ReputationWeights.PRIOR, byId(all, "WK:3002").getReputation(), 1e-9,
                "零证据的人取先验值，不是垫底 0");
    }

    @Test
    @DisplayName("R-08 可复现：同一快照两次计算逐位相等，同分按 workerId 升序")
    void reproducibleAndStableOrder() {
        requester("1");
        task("1", "completed", 1.0);
        publishes("1", "1");
        worker("3002", "同分乙");
        worker("3001", "同分甲");
        accepts("3001", "1");
        accepts("3002", "1");

        ReputationBoardVO first = service.rank(10);
        ReputationBoardVO second = service.rank(10);
        assertEquals(first.getItems().size(), second.getItems().size());
        for (int i = 0; i < first.getItems().size(); i++) {
            assertEquals(first.getItems().get(i).getWorkerId(), second.getItems().get(i).getWorkerId());
            assertEquals(first.getItems().get(i).getReputation(), second.getItems().get(i).getReputation(), 0d);
        }
        assertEquals(List.of("WK:3001", "WK:3002"),
                first.getItems().stream().map(ReputationVO::getWorkerId).toList(),
                "同分必须按 workerId 升序，不能跟着哈希顺序漂");
    }

    // ---------------------------------------------------------------- 边界与口径

    @Test
    @DisplayName("等权退化：边权传 null 与四参版本结果逐位相同")
    void equalWeightOverloadMatchesOriginal() {
        GraphSnapshot snapshot = new GraphSnapshot();
        snapshot.addNode("A", "X");
        snapshot.addNode("B", "X");
        snapshot.addNode("C", "X");
        snapshot.addEdge("A", "B", "R");
        snapshot.addEdge("B", "C", "R");
        snapshot.addEdge("C", "A", "R");

        Map<String, Double> base = PageRankCalculator.compute(snapshot, "R", 0.85, 20, 1e-9);
        Map<String, Double> withNull = PageRankCalculator.compute(snapshot, "R", 0.85, 20, 1e-9, null);
        assertEquals(base, withNull, "null 权重必须与四参版本完全一致，否则既有调用点会变");
    }

    @Test
    @DisplayName("图里没有 Worker：返回 60004")
    void noWorkersFails() {
        task("1", "completed", 1.0);
        BizException e = assertThrows(BizException.class, () -> service.rank(10));
        assertEquals(ErrorCode.GRAPH_NOT_READY.getCode(), e.getCode());
    }

    @Test
    @DisplayName("workerId 不存在：返回 40002，不凭空给一个 0.5")
    void unknownWorkerFails() {
        requester("1");
        task("1", "completed", 1.0);
        publishes("1", "1");
        worker("3001", "甲");
        accepts("3001", "1");

        BizException e = assertThrows(BizException.class, () -> service.one("9999"));
        assertEquals(ErrorCode.TARGET_NOT_FOUND.getCode(), e.getCode());
    }

    @Test
    @DisplayName("裸 id 与全局 id 两种写法查同一个人")
    void acceptsRawAndGlobalId() {
        requester("1");
        task("1", "completed", 1.0);
        publishes("1", "1");
        worker("3001", "甲");
        accepts("3001", "1");

        assertEquals(service.one("WK:3001").getWorkerId(), service.one("3001").getWorkerId());
        assertEquals(service.one("WK:3001").getReputation(), service.one("3001").getReputation(), 0d);
    }

    @Test
    @DisplayName("出参口径：reputation 4 位、pagerank 6 位，scorer 带版本")
    void outputPrecisionAndScorer() {
        requester("1");
        task("1", "completed", 0.83);
        publishes("1", "1");
        worker("3001", "甲");
        accepts("3001", "1");

        ReputationVO vo = service.one("WK:3001");
        assertEquals(ReputationWeights.SCORER, vo.getScorer());
        assertEquals(4, decimals(vo.getReputation()), "reputation 保留 4 位：" + vo.getReputation());
        assertTrue(decimals(vo.getRatingQuality()) <= 4, "ratingQuality 最多 4 位：" + vo.getRatingQuality());
        assertTrue(decimals(vo.getPagerankReputation()) <= 4, "pagerankReputation 最多 4 位：" + vo.getPagerankReputation());
        assertTrue(decimals(vo.getPagerank()) <= 6, "pagerank 保留 6 位：" + vo.getPagerank());
        assertNotEquals(0d, vo.getPagerank());
        assertFalse(vo.getReasons().isEmpty(), "理由不能为空");
        assertTrue(vo.getReasons().stream().anyMatch(r -> r.contains("有效履约")), vo.getReasons().toString());
    }

    @Test
    @DisplayName("K-01 确认：评价质量与被认可度是两个独立字段，互不顶替")
    void twoIndependentScoreFields() {
        worker("3001", "评价最高但只有一个需求方");
        worker("3002", "评价一般但多个需求方");
        // 3001：一条 1.0 分履约，评价质量拉满，但只有一条入边
        // 3002：三个不同需求方各一条 0.8 分履约，入边多、总和更高
        for (String rid : List.of("1", "2", "3")) {
            requester(rid);
        }
        task("1", "completed", 1.0);
        publishes("1", "1");
        accepts("3001", "1");
        for (String t : List.of("2", "3", "4")) {
            task(t, "completed", 0.8);
            publishes(t, t);
            accepts("3002", t);
        }

        List<ReputationVO> all = service.computeAll();
        ReputationVO goodRating = byId(all, "WK:3001");
        ReputationVO manyBackers = byId(all, "WK:3002");

        // 评价维度：3001 收到的评价明显更高
        assertTrue(goodRating.getRatingQuality() > manyBackers.getRatingQuality(),
                "评价质量分应反映收到的评价：" + goodRating.getRatingQuality()
                        + " vs " + manyBackers.getRatingQuality());
        // 认可维度：3002 有三个独立需求方投信任，归一化传播分更高
        assertTrue(manyBackers.getPagerankReputation() > goodRating.getPagerankReputation(),
                "被认可分应反映有多少独立需求方认可：" + manyBackers.getPagerankReputation()
                        + " vs " + goodRating.getPagerankReputation());
        // 两个字段各自都在 0-1 且互不相等，证明没有被合成
        for (ReputationVO vo : List.of(goodRating, manyBackers)) {
            assertTrue(vo.getRatingQuality() >= 0d && vo.getRatingQuality() <= 1d);
            assertTrue(vo.getPagerankReputation() >= 0d && vo.getPagerankReputation() <= 1d);
            assertNotEquals(vo.getRatingQuality(), vo.getPagerankReputation(),
                    "两个分项若恒等，说明实现里还是合成的一个数");
        }
        // 理由里两项都能读到
        assertTrue(manyBackers.getReasons().stream().anyMatch(r -> r.startsWith("评价质量分")));
        assertTrue(manyBackers.getReasons().stream().anyMatch(r -> r.startsWith("被认可分")));
    }

    private int decimals(double value) {
        String text = java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
        int idx = text.indexOf('.');
        return idx < 0 ? 0 : text.length() - idx - 1;
    }
}
