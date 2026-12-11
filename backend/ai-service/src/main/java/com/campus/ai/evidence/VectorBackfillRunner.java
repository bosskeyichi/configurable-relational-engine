package com.campus.ai.evidence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 语义向量回填编排（§104 E2-4，MEMORY §115 遗留项：正式库大批量回填未执行）。
 *
 * <h3>为什么编排独立于回填与存储</h3>
 * 回填服务管"文本怎么变成向量并入库"，存储层管 SQL，本类管顺序与核对：
 * 取节点目录 → 逐批嵌入入库 → <b>回填前后各取一次条数与维数分布</b>。
 * 三件事混在一起时，"回填跑了 1185 条"会变成唯一结论，
 * 而真正要回答的是"表里有多少条、维数是不是统一、和图里节点数对不对得上"。
 *
 * <h3>幂等怎么保证</h3>
 * 两层：嵌入是确定性函数（同文本同模型同向量），入库是 {@code ON CONFLICT DO UPDATE}。
 * 所以重跑不会产生重复行，只会覆盖同一 (tenant, type, id) 的旧向量。
 * 这里显式记录"回填前条数"与"回填后条数"，两者相等 + 失败数为 0 才能证明幂等成立；
 * 只说"用了 upsert"不算证据。
 *
 * <h3>失败怎么体现</h3>
 * 嵌入不可用 → {@code degraded=true} 且带原因，不把 0 条说成"回填完成"。
 * 图里没有节点 → {@code catalogEmpty=true}，也是合法状态（尚未灌图）。
 */
public class VectorBackfillRunner {

    private static final Logger log = LoggerFactory.getLogger(VectorBackfillRunner.class);

    /** 回填用的租户。默认租户 id 与 PG 表里的默认值一致。 */
    public static final String DEFAULT_TENANT = "default";

    private final GraphNodeCatalogClient catalog;
    private final VectorBackfillService backfill;
    private final PgVectorStore store;

    public VectorBackfillRunner(GraphNodeCatalogClient catalog, VectorBackfillService backfill,
                                PgVectorStore store) {
        this.catalog = catalog;
        this.backfill = backfill;
        this.store = store;
    }

    /**
     * 回填结果。
     *
     * @param before        回填前的分布（条数/维数/按类型）
     * @param after         回填后的分布
     * @param catalogNodes  图里取到的节点数
     * @param skipped       因业务 id 非数值等原因被跳过、未进回填的节点数
     * @param covered       回填后表里条数与图节点数的对照结论
     */
    public record RunnerResult(String tenantId, int catalogNodes, int skipped,
                               VectorBackfillService.BatchBackfillResult backfill,
                               Map<String, Object> before, Map<String, Object> after,
                               Map<String, Object> catalogStats, boolean catalogEmpty,
                               boolean degraded, String degradedReason,
                               List<String> checks, long elapsedMs) {

        public boolean ok() {
            return !degraded && !catalogEmpty && backfill != null && backfill.ok();
        }

        /** 供控制器直接序列化。 */
        public Map<String, Object> toView() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("tenantId", tenantId);
            out.put("catalogNodes", catalogNodes);
            out.put("skipped", skipped);
            out.put("backfill", backfill == null ? Map.of() : backfill.toView());
            out.put("before", before);
            out.put("after", after);
            out.put("catalogStats", catalogStats);
            out.put("catalogEmpty", catalogEmpty);
            out.put("degraded", degraded);
            out.put("degradedReason", degradedReason);
            out.put("checks", checks);
            out.put("elapsedMs", elapsedMs);
            out.put("ok", ok());
            return out;
        }
    }

    /**
     * 执行一次回填。
     *
     * @param nodeType  只回填该类型；null 表示全部
     * @param batchSize 批大小；≤0 用默认
     * @param limit     最多回填多少条；≤0 表示不限
     */
    public RunnerResult run(String nodeType, int batchSize, int limit) {
        long start = System.currentTimeMillis();
        List<String> checks = new ArrayList<>();

        Map<String, Object> before = store.distribution();
        String columnType = store.columnType();
        checks.add("回填前列类型: " + columnType);

        Map<String, Object> catalogStats;
        List<GraphNodeCatalogClient.CatalogNode> nodes;
        try {
            catalogStats = catalog.stats();
            nodes = catalog.allNodes();
        } catch (GraphEvidenceClient.EvidenceUnavailableException e) {
            // 取不到目录就是取不到，不能当成"图里 0 个节点"然后报成功。
            return new RunnerResult(DEFAULT_TENANT, 0, 0, null, before, store.distribution(),
                    Map.of(), false, true, "取节点目录失败: " + OllamaEmbeddingClient.describe(e),
                    checks, System.currentTimeMillis() - start);
        }

        boolean truncated = Boolean.TRUE.equals(catalogStats.get("snapshotTruncated"));
        if (truncated) {
            checks.add("快照被 max-nodes 截断，本次回填不覆盖全图");
        }
        checks.add("图内节点数: " + nodes.size() + "，按类型: " + catalogStats.get("byType"));

        List<GraphNodeCatalogClient.CatalogNode> filtered = new ArrayList<>();
        for (GraphNodeCatalogClient.CatalogNode n : nodes) {
            if (nodeType != null && !nodeType.isBlank() && !nodeType.equalsIgnoreCase(n.nodeType())) {
                continue;
            }
            filtered.add(n);
        }
        int skipped = nodes.size() - filtered.size();
        if (limit > 0 && filtered.size() > limit) {
            filtered = filtered.subList(0, limit);
            checks.add("按 limit=" + limit + " 截断，只回填前 " + limit + " 条");
        }

        if (filtered.isEmpty()) {
            checks.add("目录里没有可回填的节点（" + (nodeType == null ? "全部类型" : nodeType) + "）");
            return new RunnerResult(DEFAULT_TENANT, nodes.size(), skipped, null, before,
                    store.distribution(), catalogStats, true, false, null, checks,
                    System.currentTimeMillis() - start);
        }

        List<VectorBackfillService.NodeInput> inputs = new ArrayList<>(filtered.size());
        int textEmpty = 0;
        for (GraphNodeCatalogClient.CatalogNode n : filtered) {
            String text = VectorBackfillService.semanticText(n.nodeType(), null, n.props());
            if (text.isBlank()) {
                // 没有任何非身份属性的节点：类型名本身还是有语义的，至少用类型。
                text = n.nodeType();
            }
            try {
                inputs.add(new VectorBackfillService.NodeInput(DEFAULT_TENANT, n.nodeType(), n.nodeId(), text));
            } catch (IllegalArgumentException e) {
                // 语义文本超长：如实计入失败而不是截断后入库（截断的向量不代表这个节点）。
                textEmpty++;
                log.warn("节点 {} 语义文本不合格，跳过: {}", n.globalId(), e.getMessage());
            }
        }
        skipped += textEmpty;
        checks.add("待回填 " + inputs.size() + " 条，跳过 " + skipped + " 条");

        VectorBackfillService.BatchBackfillResult result = backfill.backfillBatched(inputs, batchSize);
        Map<String, Object> after = store.distribution();

        checks.add("回填成功 " + result.succeeded() + " 条 / 失败 " + result.failed()
                + " 条 / 共 " + result.batches() + " 批");
        checks.add("回填前条数 " + before.get("total") + " → 回填后 " + after.get("total"));
        checks.add("维数分布: " + after.get("dims"));

        if (result.embeddingUnavailable()) {
            return new RunnerResult(DEFAULT_TENANT, nodes.size(), skipped, result, before, after,
                    catalogStats, false, true, result.unavailableReason(), checks,
                    System.currentTimeMillis() - start);
        }

        log.info("回填完成: {} 条，耗时 {}ms", result.succeeded(),
                System.currentTimeMillis() - start);
        return new RunnerResult(DEFAULT_TENANT, nodes.size(), skipped, result, before, after,
                catalogStats, false, false, null, checks, System.currentTimeMillis() - start);
    }

    /**
     * 只读核对：不回填，只看表里现在的条数与维数分布。
     *
     * <p>为什么不复用 run 的返回：核对要能在不写库的前提下单独跑（生产上先看后写）。
     */
    public Map<String, Object> inspect() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("columnType", store.columnType());
        out.put("distribution", store.distribution());
        try {
            out.put("catalogStats", catalog.stats());
        } catch (GraphEvidenceClient.EvidenceUnavailableException e) {
            out.put("catalogStats", Map.of());
            out.put("catalogError", e.getMessage());
        }
        return out;
    }
}
