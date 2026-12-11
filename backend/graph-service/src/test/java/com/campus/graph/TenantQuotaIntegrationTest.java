package com.campus.graph;

import com.campus.graph.config.TenantProperties;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.engine.TenantContext;
import com.campus.graph.service.TenantQuotaService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/**
 * 配额与名单的真实链路验证（第七轮 Q-01～Q-06 的装配侧）。
 *
 * <p>为什么要这组用例：{@code TenantQuotaServiceTest} 证明判定逻辑对，但证明不了
 * <b>判定真的被接在链路上</b>。这类"能力写好了但没人调用"的问题在本项目里出现过
 * （§73 记的 resetMock 定义了却零调用），单测全绿也发现不了。
 *
 * <p>这里起完整 Spring 上下文，走真实的过滤器链与查询链路：
 * allowlist 拦在 {@code TenantFilter}、limit 收敛在 {@code GraphQueryService}。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TenantQuotaIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TenantQuotaService quotaService;

    @Autowired
    private TenantProperties tenantProps;

    @Autowired
    private GraphStore graphStore;

    @BeforeEach
    void seed() {
        if (graphStore instanceof com.campus.graph.dao.InMemoryGraphStore mem) {
            mem.clear();
        }
        TenantContext.set(TenantContext.DEFAULT);
        com.campus.graph.service.GraphDataset dataset = new com.campus.graph.service.GraphDataset();
        dataset.getDepts().add(new com.campus.graph.service.GraphDataset.NodeRow("1",
                java.util.Map.of("name", "计算机学院")));
        for (int i = 1; i <= 4; i++) {
            dataset.getStudents().add(new com.campus.graph.service.GraphDataset.NodeRow(
                    String.valueOf(20210000 + i), java.util.Map.of("name", "学生" + i, "deptId", "1")));
        }
        bulkLoad.importDataset(dataset);
        quotaService.resetRateWindows();
    }

    @Autowired
    private com.campus.graph.service.GraphBulkLoadService bulkLoad;

    @AfterEach
    void restore() {
        // 配额配置是单例：用例改完必须还原，否则会污染同容器的其他测试类
        tenantProps.getAllowlist().setTenantIds(List.of());
        tenantProps.getBlocklist().setSceneIds(List.of());
        tenantProps.getBlocklist().setIps(List.of());
        tenantProps.getQuota().setMaxScenes(8);
        tenantProps.getQuota().setMaxNodes(50000);
        tenantProps.getQuota().setMaxEventsPerMin(6000);
        tenantProps.getQuota().setMaxLimit(500);
        tenantProps.getTenants().clear();
        quotaService.resetRateWindows();
        TenantContext.clear();
    }

    private static java.util.Map<String, Object> row(String id, String name) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        return m;
    }

    @Test
    @DisplayName("Q-04 装配验证：limit 超租户上限时被收敛，stats.limitClamped=true 而不是报错")
    void limitClampWiredIntoQueryChain() throws Exception {
        tenantProps.getQuota().setMaxLimit(2);

        mockMvc.perform(get("/api/graph/graph")
                        .param("centerType", "STUDENT").param("centerId", "20210001")
                        .param("depth", "1").param("limit", "500"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.stats.limit").value(2))
                .andExpect(jsonPath("$.data.stats.limitClamped").value(true));
    }

    @Test
    @DisplayName("Q-04 装配验证：limit 未超限时不标记收敛")
    void limitNotClampedWhenUnderQuota() throws Exception {
        tenantProps.getQuota().setMaxLimit(400);

        mockMvc.perform(get("/api/graph/graph")
                        .param("centerType", "STUDENT").param("centerId", "20210001")
                        .param("depth", "1").param("limit", "10"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.stats.limit").value(10))
                .andExpect(jsonPath("$.data.stats.limitClamped").value(false));
    }

    @Test
    @DisplayName("Q-05 装配验证：allowlist 非空时，不在名单的租户在过滤器层就被 40005 拦住")
    void allowlistEnforcedByFilter() throws Exception {
        // 名单只留 t2：不带租户头的请求按 default 处理，default 不在名单内，应被拒
        tenantProps.getAllowlist().setTenantIds(List.of("t2"));

        mockMvc.perform(get("/api/graph/overview"))
                .andExpect(jsonPath("$.code").value(40005));

        // 名单为空时放行，证明上面那次拒绝确实是名单造成的
        tenantProps.getAllowlist().setTenantIds(List.of());
        mockMvc.perform(get("/api/graph/overview"))
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("Q-05 装配验证：allowlist 为空时不启用，任何租户都放行")
    void emptyAllowlistDoesNotBlock() throws Exception {
        mockMvc.perform(get("/api/graph/overview"))
                .andExpect(jsonPath("$.code").value(0));
        // 名单留空串（环境变量未设时的绑定结果）也必须视为不启用
        tenantProps.getAllowlist().setTenantIds(List.of(""));
        mockMvc.perform(get("/api/graph/overview"))
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("Q-05 顺序验证：签名校验先于名单，未签名请求回 40004 而不是 40005")
    void signatureCheckedBeforeAllowlist() throws Exception {
        tenantProps.getAllowlist().setTenantIds(List.of("t2"));
        // 带租户头但没签名：连"代表哪个租户"都还没被证明，不该按租户查名单
        mockMvc.perform(get("/api/graph/overview").header("X-Tenant-Id", "t9"))
                .andExpect(jsonPath("$.code").value(40004));
    }

    @Test
    @DisplayName("Q-06 装配验证：blocklist 的 IP 命中时在过滤器层拒绝")
    void ipBlocklistEnforcedByFilter() throws Exception {
        tenantProps.getBlocklist().setIps(List.of("10.9.9.9"));

        mockMvc.perform(get("/api/graph/overview").header("X-Forwarded-For", "10.9.9.9"))
                .andExpect(jsonPath("$.code").value(40005));

        mockMvc.perform(get("/api/graph/overview").header("X-Forwarded-For", "10.9.9.10"))
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("Q-02 装配验证：节点数配额接在批量导入前，超限时整批不写")
    void nodeQuotaWiredIntoBulkLoad() {
        tenantProps.getQuota().setMaxNodes(10);
        long before = graphStore.counts().get("nodes");

        com.campus.graph.service.GraphDataset extra = new com.campus.graph.service.GraphDataset();
        for (int i = 1; i <= 20; i++) {
            extra.getStudents().add(new com.campus.graph.service.GraphDataset.NodeRow(
                    String.valueOf(20299000 + i), java.util.Map.of("name", "超限" + i, "deptId", "1")));
        }

        com.campus.graph.common.BizException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.campus.graph.common.BizException.class, () -> bulkLoad.importDataset(extra));
        assertEquals(com.campus.graph.common.ErrorCode.TENANT_QUOTA_EXCEEDED.getCode(), e.getCode());
        // 关键断言：拒绝必须发生在写入之前，不能留下半张图
        assertEquals(before, graphStore.counts().get("nodes"), "超限时不应写入任何节点");
    }

    @Test
    @DisplayName("Q-01 装配验证：场景数配额接在场景加载前")
    void sceneQuotaWiredIntoLoader() throws Exception {
        var loader = new com.campus.graph.engine.SceneConfigLoader(engineRoot(), new com.fasterxml.jackson.databind.ObjectMapper(),
                quotaService);
        tenantProps.getQuota().setMaxScenes(1);
        List<String> available = loader.availableSceneIds("default");
        assertTrue(available.size() > 1, "测试依赖场景目录里有多个场景，实际：" + available);

        // 配额超限走 42901（与节点数、事件速率同一个码）：调用方动作一致，都是找管理员
        com.campus.graph.common.BizException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.campus.graph.common.BizException.class, () -> loader.loadAll("default"));
        assertEquals(com.campus.graph.common.ErrorCode.TENANT_QUOTA_EXCEEDED.getCode(), e.getCode());
        assertTrue(e.getMessage().contains("场景数"), "消息应指明维度：" + e.getMessage());
        assertTrue(e.getMessage().contains(String.valueOf(available.size())),
                "消息应带当前场景数：" + e.getMessage());
    }

    @Test
    @DisplayName("Q-06 装配验证：blocklist 的场景熔断接在场景加载前")
    void sceneBlocklistWiredIntoLoader() {
        tenantProps.getBlocklist().setSceneIds(List.of("service-dispatch"));
        var loader = new com.campus.graph.engine.SceneConfigLoader(engineRoot(), new com.fasterxml.jackson.databind.ObjectMapper(),
                quotaService);

        com.campus.graph.common.BizException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.campus.graph.common.BizException.class, () -> loader.load("default", "service-dispatch"));
        assertEquals(com.campus.graph.common.ErrorCode.TENANT_NOT_ALLOWED.getCode(), e.getCode());

        // 其他场景不受影响
        org.junit.jupiter.api.Assertions.assertNotNull(loader.load("default", "campus"));
    }

    /** 仓库里的配置根目录：与既有用例同一取法，mvn 从模块目录跑也能找到。 */
    private static java.nio.file.Path engineRoot() {
        for (String candidate : List.of("config/engine", "../config/engine", "../../config/engine")) {
            java.nio.file.Path p = java.nio.file.Path.of(candidate);
            if (java.nio.file.Files.isDirectory(p)) {
                return p.toAbsolutePath();
            }
        }
        throw new IllegalStateException("找不到 config/engine");
    }
}
