package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphIds;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 按租户用量接口（§4.18）。
 *
 * <p><b>核心验收点是 {@link #twoTenantsReturnDifferentCounts()}</b>：
 * 改造前 overview 用全库 {@code counts()}，default 与 t2 都返回 225——两个租户报同一份数。
 * 只有「两个不同租户返回不同值」这一条能证明口径真的改对了；
 * 「有数据租户返回非零」这种断言在全库口径下也会通过，证明不了任何事。
 */
class TenantUsageServiceTest {

    private static final String TENANT_A = "default";
    private static final String TENANT_B = "t2";

    private InMemoryGraphStore store;
    private TenantUsageService service;
    private GraphTypeCatalog catalog;

    @BeforeEach
    void setUp() {
        TenantContext.set(TENANT_A);
        Path root = GraphSceneTypes.resolveRoot("config/engine");
        assertNotNull(root, "找不到 config/engine，本用例需要真实场景配置来解析 task 类型");
        GraphSceneTypes types = new GraphSceneTypes(root.toString(), "campus");
        types.init();
        catalog = types.catalog();
        store = new InMemoryGraphStore();
        store.setCatalog(catalog);
        service = new TenantUsageService(store, null, types);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private GraphTypeRef type(String label) {
        return catalog.byLabel(label).orElseThrow();
    }

    /** 在指定租户上下文里建节点，模拟真实写入路径（GraphIds 会加租户前缀）。 */
    private void insertNodes(String tenant, String label, String prefix, int count) {
        TenantContext.callAs(tenant, () -> {
            GraphTypeRef t = type(label);
            for (int i = 0; i < count; i++) {
                store.upsertNode(t, prefix + i, new LinkedHashMap<>());
            }
            return null;
        });
    }

    // ---------------------------------------------------------------- 核心验收点

    @Test
    @DisplayName("两个不同租户返回不同用量（证明不是全库口径）")
    void twoTenantsReturnDifferentCounts() {
        insertNodes(TENANT_A, "STUDENT", "A", 3);
        insertNodes(TENANT_B, "STUDENT", "B", 7);

        Map<String, Object> usageA = service.usageOf(TENANT_A);
        Map<String, Object> usageB = service.usageOf(TENANT_B);

        assertEquals(3L, usageA.get("usedNodes"), "default 租户 3 个节点");
        assertEquals(7L, usageB.get("usedNodes"), "t2 租户 7 个节点");
        assertNotEquals(usageA.get("usedNodes"), usageB.get("usedNodes"),
                "两个租户必须返回不同的数——相同就说明走的是全库 counts()，"
                        + "而这正是改造前的缺陷（default 与 t2 都报 225）");
        // 全库共 10 个：若任一租户返回 10，说明口径仍是全库
        assertNotEquals(10L, usageA.get("usedNodes"), "default 不能拿到全库总数");
        assertNotEquals(10L, usageB.get("usedNodes"), "t2 不能拿到全库总数");
    }

    @Test
    @DisplayName("有数据租户返回真实值，且与存储的按租户计数一致")
    void tenantWithDataReturnsRealCount() {
        insertNodes(TENANT_A, "STUDENT", "A", 5);

        Map<String, Object> usage = service.usageOf(TENANT_A);

        assertEquals(TENANT_A, usage.get("tenantId"));
        assertEquals("tenant-usage", usage.get("scope"), "scope 必须标明是单租户用量");
        assertEquals(5L, usage.get("usedNodes"));
        assertEquals(Boolean.TRUE, usage.get("usageAvailable"));
        assertEquals(5L, store.countNodesOfTenant(TENANT_A), "与存储口径一致");
    }

    @Test
    @DisplayName("空租户返回 0，不是 null（能数出来且确实为 0）")
    void emptyTenantReturnsZero() {
        insertNodes(TENANT_A, "STUDENT", "A", 2);

        Map<String, Object> usage = service.usageOf("t9");

        assertEquals(0L, usage.get("usedNodes"), "空租户是 0，不是 null");
        assertEquals(Boolean.TRUE, usage.get("usageAvailable"),
                "能数出来就是可用，0 是合法结果");
    }

    // ---------------------------------------------------------------- 用量 vs 上限

    @Test
    @DisplayName("字段名用 used* 前缀，与上限的 max* 前缀物理分开")
    void fieldNamesDistinguishUsageFromLimit() {
        insertNodes(TENANT_A, "STUDENT", "A", 4);

        Map<String, Object> usage = service.usageOf(TENANT_A);

        assertTrue(usage.containsKey("usedNodes"), "用量字段必须带 used 前缀");
        assertTrue(usage.containsKey("usedTasks"));
        // 用量接口不得出现 max* 字段：混在一起会让调用方读反
        for (String key : usage.keySet()) {
            assertTrue(!key.startsWith("max"),
                    "用量接口不该出现上限字段：" + key + "——上限走 /quota");
        }
    }

    @Test
    @DisplayName("withQuota 视图把上限单独放进 limits 段，不摊平到顶层")
    void quotaSeparatedIntoLimitsBlock() {
        insertNodes(TENANT_A, "STUDENT", "A", 4);
        com.campus.graph.config.TenantProperties props = new com.campus.graph.config.TenantProperties();
        TenantQuotaService quota = new TenantQuotaService(props, store);
        TenantUsageService withQuota = new TenantUsageService(store, quota);

        Map<String, Object> out = withQuota.usageWithQuota(TENANT_A);

        assertEquals(4L, out.get("usedNodes"));
        assertNotNull(out.get("limits"), "上限必须单独一段");
        @SuppressWarnings("unchecked")
        Map<String, Object> limits = (Map<String, Object>) out.get("limits");
        assertTrue(limits.containsKey("maxNodes"));
        assertTrue(limits.containsKey("maxTasks"));
        // 顶层不出现 maxNodes：混在同一层时字段名前缀是唯一区分，而前缀最容易被复制弄丢
        assertTrue(!out.containsKey("maxNodes"));
    }

    // ---------------------------------------------------------------- 异常与边界

    @Test
    @DisplayName("非法租户 id 拒绝（40005），不静默回落 default")
    void invalidTenantRejected() {
        BizException e = assertThrows(BizException.class,
                () -> service.usageOf("bad tenant!"));
        assertEquals(ErrorCode.TENANT_INVALID.getCode(), e.getCode());
    }

    @Test
    @DisplayName("空租户 id 拒绝（40001）")
    void blankTenantRejected() {
        BizException e = assertThrows(BizException.class, () -> service.usageOf("  "));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e.getCode());
    }

    @Test
    @DisplayName("存储不支持按租户计数时返回 null 并标不可用，不回落全库数、不按 0 处理")
    void unsupportedStoreYieldsNull() {
        // 用一个只实现 counts() 的存储替身：countNodesOfTenant 走默认实现返回 -1
        com.campus.graph.dao.GraphStore bare = new com.campus.graph.dao.GraphStore() {
            @Override public boolean upsertNode(GraphTypeRef t, String id, Map<String, Object> p) { return false; }
            @Override public boolean deleteNode(GraphTypeRef t, String id) { return false; }
            @Override public boolean upsertEdge(GraphTypeRef f, String fi,
                                                com.campus.graph.domain.RelationTypeRef r, String ti,
                                                Map<String, Object> p) { return false; }
            @Override public int deleteEdges(GraphTypeRef t, String id,
                                             com.campus.graph.domain.RelationTypeRef r) { return 0; }
            @Override public com.campus.graph.domain.GraphView findSubgraph(
                    GraphTypeRef t, String id, int d, int l) {
                return new com.campus.graph.domain.GraphView();
            }
            @Override public Map<String, Object> nodeProps(GraphTypeRef t, String id) { return Map.of(); }
            @Override public int applyBatch(com.campus.graph.domain.GraphEffectBatch b) { return 0; }
            @Override public boolean nodeExists(GraphTypeRef t, String id) { return false; }
            @Override public com.campus.graph.algorithm.GraphSnapshot loadSnapshot(
                    java.util.List<String> n, java.util.List<String> e, int m) {
                return new com.campus.graph.algorithm.GraphSnapshot();
            }
            @Override public Map<String, Long> counts() { return Map.of("nodes", 225L, "edges", 100L); }
            @Override public boolean ping() { return true; }
            @Override public String storeType() { return "bare"; }
        };
        TenantUsageService svc = new TenantUsageService(bare, null);

        Map<String, Object> usage = svc.usageOf(TENANT_A);

        assertNull(usage.get("usedNodes"), "数不出来就是 null，不是 225（全库）也不是 0");
        assertEquals(Boolean.FALSE, usage.get("usageAvailable"));
        assertNotNull(usage.get("usageNote"));
    }

    // ---------------------------------------------------------------- 概览口径修正

    @Test
    @DisplayName("overview 的逐租户用量也按租户口径，不再是全库同一份数")
    void overviewUsesPerTenantCount() {
        insertNodes(TENANT_A, "STUDENT", "A", 3);
        insertNodes(TENANT_B, "STUDENT", "B", 6);
        TenantOverviewService overview = new TenantOverviewService(store, null);

        Map<String, Object> out = overview.overview(java.util.List.of(TENANT_A, TENANT_B), "test");
        @SuppressWarnings("unchecked")
        java.util.List<Map<String, Object>> rows =
                (java.util.List<Map<String, Object>>) out.get("tenants");

        assertEquals(3L, rows.get(0).get("usedNodes"));
        assertEquals(6L, rows.get(1).get("usedNodes"));
        assertNotEquals(rows.get(0).get("usedNodes"), rows.get(1).get("usedNodes"),
                "改造前两个租户都是全库 225；现在必须各自不同");
    }

    @Test
    @DisplayName("overview 汇总在有租户数不出来时为 null，不藏成偏小数")
    void overviewAggregateNullWhenPartial() {
        insertNodes(TENANT_A, "STUDENT", "A", 2);
        // 用一个不支持按租户计数的存储
        com.campus.graph.dao.GraphStore bare = new com.campus.graph.dao.GraphStore() {
            @Override public boolean upsertNode(GraphTypeRef t, String id, Map<String, Object> p) { return false; }
            @Override public boolean deleteNode(GraphTypeRef t, String id) { return false; }
            @Override public boolean upsertEdge(GraphTypeRef f, String fi,
                                                com.campus.graph.domain.RelationTypeRef r, String ti,
                                                Map<String, Object> p) { return false; }
            @Override public int deleteEdges(GraphTypeRef t, String id,
                                             com.campus.graph.domain.RelationTypeRef r) { return 0; }
            @Override public com.campus.graph.domain.GraphView findSubgraph(
                    GraphTypeRef t, String id, int d, int l) {
                return new com.campus.graph.domain.GraphView();
            }
            @Override public Map<String, Object> nodeProps(GraphTypeRef t, String id) { return Map.of(); }
            @Override public int applyBatch(com.campus.graph.domain.GraphEffectBatch b) { return 0; }
            @Override public boolean nodeExists(GraphTypeRef t, String id) { return false; }
            @Override public com.campus.graph.algorithm.GraphSnapshot loadSnapshot(
                    java.util.List<String> n, java.util.List<String> e, int m) {
                return new com.campus.graph.algorithm.GraphSnapshot();
            }
            @Override public Map<String, Long> counts() { return Map.of("nodes", 225L, "edges", 100L); }
            @Override public boolean ping() { return true; }
            @Override public String storeType() { return "bare"; }
        };
        TenantOverviewService overview = new TenantOverviewService(bare, null);

        Map<String, Object> out = overview.overview(java.util.List.of(TENANT_A), "test");
        @SuppressWarnings("unchecked")
        Map<String, Object> aggregate = (Map<String, Object>) out.get("aggregate");

        assertNull(aggregate.get("usedNodes"),
                "有租户数不出来时汇总必须是 null——给一个偏小的数会让人以为配额还宽裕");
    }
}
