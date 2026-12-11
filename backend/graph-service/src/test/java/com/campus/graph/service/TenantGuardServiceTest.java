package com.campus.graph.service;

import com.campus.graph.config.TenantProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 名单与配额运维视图（§104 E3-6）。
 *
 * <p>这组断言的重点是「看到的就是生效的」：快照里的名单必须与判定用的是同一份，
 * 按租户覆盖后的配额必须是合并后的值而不是原始声明值。否则运维照快照核对会核错。
 */
class TenantGuardServiceTest {

    private TenantProperties props;
    private TenantGuardService service;

    @BeforeEach
    void setUp() {
        props = new TenantProperties();
        service = new TenantGuardService(props);
    }

    @Test
    @DisplayName("G-01 空名单标注为未启用，不能显示成「名单为空所以拒绝一切」")
    void emptyAllowlistIsDisabled() {
        Map<String, Object> snap = service.snapshot();
        @SuppressWarnings("unchecked")
        Map<String, Object> allow = (Map<String, Object>) snap.get("allowlist");
        assertEquals(List.of(), allow.get("tenantIds"));
        assertFalse((Boolean) allow.get("enabled"));
    }

    @Test
    @DisplayName("G-02 空白项被清掉后名单才算启用（空串不等于配了租户）")
    void blankEntriesDoNotEnableAllowlist() {
        props.getAllowlist().setTenantIds(List.of("", "  "));
        @SuppressWarnings("unchecked")
        Map<String, Object> allow = (Map<String, Object>) service.snapshot().get("allowlist");
        assertEquals(List.of(), allow.get("tenantIds"));
        assertFalse((Boolean) allow.get("enabled"));

        props.getAllowlist().setTenantIds(List.of("tenantA"));
        @SuppressWarnings("unchecked")
        Map<String, Object> allow2 = (Map<String, Object>) service.snapshot().get("allowlist");
        assertTrue((Boolean) allow2.get("enabled"));
    }

    @Test
    @DisplayName("G-03 按租户覆盖后的配额是合并值：只改一项，其余沿用全局默认")
    void tenantQuotaIsMergedNotReplaced() {
        props.getQuota().setMaxNodes(50000);
        props.getQuota().setMaxScenes(8);
        TenantProperties.Quota patch = new TenantProperties.Quota();
        patch.setMaxNodes(100);
        TenantProperties.TenantOverride item = new TenantProperties.TenantOverride();
        item.setQuota(patch);
        props.getTenants().put("tenantA", item);

        Map<String, Object> q = service.quotaOf("tenantA");
        assertEquals(100, q.get("maxNodes"));
        // 未覆盖项必须是全局默认，不能变成 null——否则运维会以为「这个租户没有场景上限」
        assertEquals(8, q.get("maxScenes"));
        assertEquals(2000, q.get("maxTasks"));
    }

    @Test
    @DisplayName("G-04 快照里按租户的黑名单是并集：租户配置不能解除平台级熔断")
    void tenantBlocklistIsUnion() {
        props.getBlocklist().setSceneIds(List.of("campus"));
        TenantProperties.Blocklist extra = new TenantProperties.Blocklist();
        extra.setSceneIds(List.of("service-dispatch"));
        TenantProperties.TenantOverride item = new TenantProperties.TenantOverride();
        item.setBlocklist(extra);
        props.getTenants().put("tenantA", item);

        @SuppressWarnings("unchecked")
        Map<String, Object> tenants = (Map<String, Object>) service.snapshot().get("tenants");
        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) ((Map<String, Object>) tenants.get("tenantA")).get("blocklist");
        @SuppressWarnings("unchecked")
        List<String> scenes = (List<String>) block.get("sceneIds");
        assertTrue(scenes.contains("campus"), "平台级熔断不能被租户配置解除：" + scenes);
        assertTrue(scenes.contains("service-dispatch"));
    }

    @Test
    @DisplayName("G-05 未知租户返回全局默认配额，不报错也不返回空")
    void unknownTenantFallsBackToDefault() {
        props.getQuota().setMaxTasks(1234);
        assertEquals(1234, service.quotaOf("nobody").get("maxTasks"));
        assertEquals(1234, service.quotaOf(null).get("maxTasks"));
    }
}
