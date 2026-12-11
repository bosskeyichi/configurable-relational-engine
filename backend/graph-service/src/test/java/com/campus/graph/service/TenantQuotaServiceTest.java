package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.TenantProperties;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.engine.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 租户配额与黑白名单（docs/第七轮多租户配置隔离设计.md §6.4 的 Q-01～Q-06）。
 *
 * <p>这组用例的重点不是"函数能返回布尔值"，而是三个容易做错的口径：
 * <ol>
 *   <li>前三项拒绝、第四项收敛——limit 也做成拒绝会让前端每换一次页面尺寸就报错；</li>
 *   <li>allowlist 为空表示<b>不启用</b>，不能因为空集合就把所有租户拒掉；</li>
 *   <li>blocklist 场景熔断只停那一个场景，同租户其他场景照常。</li>
 * </ol>
 */
class TenantQuotaServiceTest {

    private TenantProperties props;
    private GraphStore graphStore;
    private TenantQuotaService service;

    @BeforeEach
    void setUp() {
        props = new TenantProperties();
        graphStore = mock(GraphStore.class);
        // 配额判定的口径是 countNodesOfTenant（按租户前缀计数），不是全库 counts()。
        // 这里两个都 stub：counts() 留给"不该被配额用到"的断言，countNodesOfTenant 才是判据。
        when(graphStore.counts()).thenReturn(Map.of("nodes", 100L, "edges", 200L));
        when(graphStore.countNodesOfTenant(anyString())).thenReturn(100L);
        service = new TenantQuotaService(props, graphStore);
        service.resetRateWindows();
    }

    // ---------------------------------------------------------------- Q-01 场景数

    @Test
    @DisplayName("Q-01 场景数超限：超过 maxScenes 拒绝 42901，消息带当前与上限")
    void sceneCountExceeded() {
        props.getQuota().setMaxScenes(3);

        // 恰好等于上限不算超限：maxScenes=3 表示"最多 3 个"
        service.assertSceneCount("default", 3);

        BizException e = assertThrows(BizException.class, () -> service.assertSceneCount("default", 4));
        assertEquals(ErrorCode.TENANT_QUOTA_EXCEEDED.getCode(), e.getCode());
        assertTrue(e.getMessage().contains("4"), "消息应带当前值：" + e.getMessage());
        assertTrue(e.getMessage().contains("3"), "消息应带上限：" + e.getMessage());
    }

    @Test
    @DisplayName("Q-01 场景数按租户覆盖取值，未覆盖的租户用全局默认")
    void sceneCountUsesTenantOverride() {
        props.getQuota().setMaxScenes(3);
        TenantProperties.Quota override = new TenantProperties.Quota();
        override.setMaxScenes(1);
        TenantProperties.TenantOverride item = new TenantProperties.TenantOverride();
        item.setQuota(override);
        props.getTenants().put("t2", item);

        service.assertSceneCount("default", 3);
        assertThrows(BizException.class, () -> service.assertSceneCount("t2", 2));
    }

    // ---------------------------------------------------------------- Q-02 节点数

    @Test
    @DisplayName("Q-02 节点数超限：当前 100 + 本次写入超过上限即拒绝，消息带三个数")
    void nodeQuotaExceeded() {
        props.getQuota().setMaxNodes(150);

        service.assertNodeQuota("default", 50);

        BizException e = assertThrows(BizException.class, () -> service.assertNodeQuota("default", 51));
        assertEquals(ErrorCode.TENANT_QUOTA_EXCEEDED.getCode(), e.getCode());
        String msg = e.getMessage();
        assertTrue(msg.contains("100"), "消息应带当前节点数：" + msg);
        assertTrue(msg.contains("51"), "消息应带本次写入：" + msg);
        assertTrue(msg.contains("150"), "消息应带上限：" + msg);
        // 结构化明细：前端按 dimension 分流文案，不需要解析中文消息
        assertEquals("nodes", e.getDetails().get("dimension"));
        assertEquals(100L, e.getDetails().get("current"));
        assertEquals(150, e.getDetails().get("limit"));
        assertEquals("default", e.getDetails().get("tenant"));
    }

    @Test
    @DisplayName("Q-02 节点数按租户各自计数：A 的数据不挤占 B 的配额")
    void nodeQuotaCountsPerTenant() {
        props.getQuota().setMaxNodes(150);
        // 租户 A 已有 100 个节点，租户 B 只有 10 个
        when(graphStore.countNodesOfTenant("tenantA")).thenReturn(100L);
        when(graphStore.countNodesOfTenant("tenantB")).thenReturn(10L);

        assertThrows(BizException.class, () -> service.assertNodeQuota("tenantA", 51), "A 应超限");
        // 关键断言：B 不被 A 的数据挤掉。改造前用全库 counts() 时这里必然失败
        service.assertNodeQuota("tenantB", 100);
    }

    @Test
    @DisplayName("Q-02 存储数不出租户节点数时拒绝写入，不当成没超限")
    void nodeQuotaRefusesWhenTenantCountUnavailable() {
        when(graphStore.countNodesOfTenant(anyString())).thenReturn(-1L);

        BizException e = assertThrows(BizException.class, () -> service.assertNodeQuota("default", 1));
        assertEquals(ErrorCode.TENANT_QUOTA_EXCEEDED.getCode(), e.getCode());
        assertEquals(-1L, e.getDetails().get("current"));
    }

    @Test
    @DisplayName("Q-02 存储不可用时抛内部错误，不把\"数不出来\"当成没超限")
    void nodeQuotaFailsLoudlyWhenStoreBroken() {
        GraphStore broken = mock(GraphStore.class);
        when(broken.countNodesOfTenant(anyString())).thenThrow(new IllegalStateException("connection refused"));
        TenantQuotaService svc = new TenantQuotaService(props, broken);

        BizException e = assertThrows(BizException.class, () -> svc.assertNodeQuota("default", 1));
        assertEquals(ErrorCode.INTERNAL_ERROR.getCode(), e.getCode());
    }

    // ---------------------------------------------------------------- Q-07 任务数（E3-8）

    @Test
    @DisplayName("Q-07 任务数达到上限即拒绝发布，data 带 dimension=tasks")
    void taskQuotaExceeded() {
        props.getQuota().setMaxTasks(5);

        service.assertTaskQuota("default", 4);
        BizException e = assertThrows(BizException.class, () -> service.assertTaskQuota("default", 5));
        assertEquals(ErrorCode.TENANT_QUOTA_EXCEEDED.getCode(), e.getCode());
        assertEquals("tasks", e.getDetails().get("dimension"));
        assertEquals(5L, e.getDetails().get("current"));
        assertEquals(5, e.getDetails().get("limit"));
        assertTrue(e.getMessage().contains("5"), "消息应带当前与上限：" + e.getMessage());
    }

    @Test
    @DisplayName("Q-07 任务数按租户覆盖取值，未覆盖的租户用全局默认")
    void taskQuotaUsesTenantOverride() {
        props.getQuota().setMaxTasks(10);
        TenantProperties.Quota override = new TenantProperties.Quota();
        override.setMaxTasks(2);
        TenantProperties.TenantOverride item = new TenantProperties.TenantOverride();
        item.setQuota(override);
        props.getTenants().put("t2", item);

        service.assertTaskQuota("default", 9);
        assertThrows(BizException.class, () -> service.assertTaskQuota("t2", 2));
    }

    @Test
    @DisplayName("Q-02 没有存储时按 0 起算，只判本次写入")
    void nodeQuotaWithoutStore() {
        TenantQuotaService svc = new TenantQuotaService(props);
        props.getQuota().setMaxNodes(10);
        svc.assertNodeQuota("default", 10);
        assertThrows(BizException.class, () -> svc.assertNodeQuota("default", 11));
    }

    // ---------------------------------------------------------------- Q-03 事件速率

    @Test
    @DisplayName("Q-03 事件速率超限：第 maxEventsPerMin+1 条被限流 42901")
    void eventRateLimited() {
        props.getQuota().setMaxEventsPerMin(3);

        for (int i = 0; i < 3; i++) {
            service.acquireEvent("default");
        }
        BizException e = assertThrows(BizException.class, () -> service.acquireEvent("default"));
        assertEquals(ErrorCode.TENANT_QUOTA_EXCEEDED.getCode(), e.getCode());
        assertTrue(e.getMessage().contains("3"), "消息应带上限：" + e.getMessage());
        // 限流语义随 42901 一起返回：默认是本地窗口，不能报成 redis
        assertEquals("local", e.getDetails().get("mode"));
        assertEquals("eventsPerMin", e.getDetails().get("dimension"));
    }

    @Test
    @DisplayName("Q-03 换成共享计数后计数来自注入的实现，mode 如实报 redis")
    void eventRateUsesInjectedCounter() {
        // 用一个与本地窗口无关的计数器：如果服务没真正委托，这条会立刻失败
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        com.campus.graph.service.ratelimit.EventRateCounter counter =
                new com.campus.graph.service.ratelimit.EventRateCounter() {
                    @Override
                    public long incrementAndGet(String key, long windowSeconds) {
                        return calls.incrementAndGet();
                    }

                    @Override
                    public String mode() {
                        return "redis";
                    }

                    @Override
                    public void reset() {
                        calls.set(0);
                    }
                };
        props.getQuota().setMaxEventsPerMin(2);
        TenantQuotaService svc = new TenantQuotaService(props, graphStore, counter);

        svc.acquireEvent("default");
        svc.acquireEvent("default");
        BizException e = assertThrows(BizException.class, () -> svc.acquireEvent("default"));
        assertEquals("redis", e.getDetails().get("mode"));
        assertEquals("redis", svc.rateLimitMode());
        assertEquals(3, calls.get(), "三次调用应全部落到注入的计数器上");
    }

    @Test
    @DisplayName("Q-03 速率按租户隔离：一个租户打满不影响另一个")
    void eventRateIsPerTenant() {
        props.getQuota().setMaxEventsPerMin(2);

        service.acquireEvent("default");
        service.acquireEvent("default");
        assertThrows(BizException.class, () -> service.acquireEvent("default"));
        // 另一个租户自己的额度还没用
        service.acquireEvent("t2");
        service.acquireEvent("t2");
    }

    // ---------------------------------------------------------------- Q-04 limit 收敛

    @Test
    @DisplayName("Q-04 查询 limit 超限：收敛不拒绝，clamped=true")
    void limitClampedNotRejected() {
        props.getQuota().setMaxLimit(200);

        TenantQuotaService.ClampResult over = service.clampLimit("default", 500, 500);
        assertEquals(200, over.limit());
        assertTrue(over.clamped());

        TenantQuotaService.ClampResult under = service.clampLimit("default", 150, 500);
        assertEquals(150, under.limit());
        assertFalse(under.clamped());
    }

    @Test
    @DisplayName("Q-04 租户配额不能突破全局性能红线：取两者较小值")
    void tenantLimitCannotExceedGlobalRedLine() {
        props.getQuota().setMaxLimit(1000);
        // 租户上限比全局宽时，全局红线仍然生效
        TenantQuotaService.ClampResult r = service.clampLimit("default", 800, 500);
        assertEquals(500, r.limit());
        assertTrue(r.clamped());
    }

    // ---------------------------------------------------------------- Q-05 allowlist

    @Test
    @DisplayName("Q-05 allowlist 外租户：40005 拒绝")
    void tenantNotInAllowlistRejected() {
        props.getAllowlist().setTenantIds(List.of("default", "t2", "t3"));

        service.assertTenantAllowed("t2");

        BizException e = assertThrows(BizException.class, () -> service.assertTenantAllowed("t9"));
        assertEquals(ErrorCode.TENANT_NOT_ALLOWED.getCode(), e.getCode());
        assertTrue(e.getMessage().contains("t9"));
    }

    @Test
    @DisplayName("Q-05 allowlist 为空表示不启用，任何租户都放行（向后兼容）")
    void emptyAllowlistMeansDisabled() {
        props.getAllowlist().setTenantIds(List.of());
        service.assertTenantAllowed("default");
        service.assertTenantAllowed("any-tenant");

        // 环境变量留空时 YAML 会绑成 [""]，必须收敛成空集合而不是"名单里只有空串"
        props.getAllowlist().setTenantIds(List.of(""));
        assertTrue(props.getAllowlist().getTenantIds().isEmpty());
        service.assertTenantAllowed("default");
    }

    @Test
    @DisplayName("Q-05 当前上下文租户的准入判定走同一口径")
    void currentTenantAllowlist() {
        props.getAllowlist().setTenantIds(List.of("t2"));
        TenantContext.runAs("t2", () -> service.assertCurrentTenantAllowed());
        assertThrows(BizException.class,
                () -> TenantContext.runAs("t3", () -> service.assertCurrentTenantAllowed()));
    }

    // ---------------------------------------------------------------- Q-06 blocklist

    @Test
    @DisplayName("Q-06 blocklist 场景熔断：该场景拒绝，同租户其他场景正常")
    void blockedSceneOnlyAffectsThatScene() {
        props.getBlocklist().setSceneIds(List.of("location-service"));

        assertThrows(BizException.class, () -> service.assertSceneAllowed("default", "location-service"));
        // 同租户其他场景照常
        service.assertSceneAllowed("default", "campus");
        service.assertSceneAllowed("default", "service-dispatch");
    }

    @Test
    @DisplayName("Q-06 租户级 blocklist 与全局是并集，租户配置不能解除全局熔断")
    void tenantBlocklistIsUnionNotReplace() {
        props.getBlocklist().setSceneIds(List.of("location-service"));
        TenantProperties.Blocklist tenantBlock = new TenantProperties.Blocklist();
        tenantBlock.setSceneIds(List.of("campus"));
        TenantProperties.TenantOverride item = new TenantProperties.TenantOverride();
        item.setBlocklist(tenantBlock);
        props.getTenants().put("t2", item);

        // 租户自己的场景被熔断
        assertThrows(BizException.class, () -> service.assertSceneAllowed("t2", "campus"));
        // 全局熔断在 t2 上依然有效——否则租户只要写一条自己的 blocklist 就能绕过平台熔断
        assertThrows(BizException.class, () -> service.assertSceneAllowed("t2", "location-service"));
        // 未列出的场景正常
        service.assertSceneAllowed("t2", "service-dispatch");
    }

    @Test
    @DisplayName("Q-06 IP 熔断：命中即封，未命中放行")
    void ipBlocklist() {
        props.getBlocklist().setIps(List.of("10.0.0.9"));

        assertTrue(service.isIpBlocked("default", "10.0.0.9"));
        assertFalse(service.isIpBlocked("default", "10.0.0.10"));
        assertFalse(service.isIpBlocked("default", null));
    }

    // ---------------------------------------------------------------- 配置合并

    @Test
    @DisplayName("租户配额字段级合并：只覆盖写了的项，其余沿用全局")
    void quotaFieldLevelMerge() {
        props.getQuota().setMaxScenes(8);
        props.getQuota().setMaxNodes(50000);
        TenantProperties.Quota patch = new TenantProperties.Quota();
        patch.setMaxNodes(100);
        TenantProperties.TenantOverride item = new TenantProperties.TenantOverride();
        item.setQuota(patch);
        props.getTenants().put("t2", item);

        TenantProperties.Quota t2 = service.quotaOf("t2");
        assertEquals(100, t2.getMaxNodes(), "覆盖项生效");
        assertEquals(8, t2.getMaxScenes(), "未覆盖项沿用全局");
        assertEquals(6000, t2.getMaxEventsPerMin());
        assertEquals(500, t2.getMaxLimit());
    }

    @Test
    @DisplayName("默认值与设计 §3.1 一致：8 / 50000 / 6000 / 500")
    void defaultsMatchDesign() {
        TenantProperties.Quota q = new TenantProperties().getQuota();
        assertEquals(8, q.getMaxScenes());
        assertEquals(50000, q.getMaxNodes());
        assertEquals(6000, q.getMaxEventsPerMin());
        assertEquals(500, q.getMaxLimit());
    }
}
