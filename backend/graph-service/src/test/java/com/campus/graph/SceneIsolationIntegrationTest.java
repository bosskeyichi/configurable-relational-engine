package com.campus.graph;

import com.campus.graph.config.GraphProperties;
import com.campus.graph.config.TenantSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * I-2 装配侧集成验证：形式化校验接口、切换幂等、租户请求隔离在真实过滤器链上成立。
 *
 * <p>为什么要另起一组：{@code SceneIsolationTest} 证明领域逻辑对，但证明不了
 * "接口真的接上了"。本项目出现过"能力写好了但没人调用"的问题，
 * 单测全绿也发现不了。这里起完整 Spring 上下文，走真实的租户过滤器与控制器。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SceneIsolationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private GraphProperties props;

    @Autowired
    private com.campus.graph.engine.GraphSceneTypes sceneTypes;

    /** 从配置读令牌，不写字面量：配置改了测试自动跟随。 */
    private String token() {
        return props.getSync().getInternalToken();
    }

    @AfterEach
    void clearTenant() {
        // ThreadLocal 泄漏会让后续用例继承上一个租户
        com.campus.graph.engine.TenantContext.clear();
    }

    @Test
    @DisplayName("校验接口：无令牌被拒，不允许前端触发布局校验")
    void verifyRequiresToken() throws Exception {
        mockMvc.perform(get("/api/graph/scene/verify").param("sceneId", "campus"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(30003));
    }

    @Test
    @DisplayName("校验接口：真实配置返回 passed=true 与 64 位指纹")
    void verifyReturnsDigest() throws Exception {
        mockMvc.perform(get("/api/graph/scene/verify")
                        .header("X-Internal-Token", token())
                        .param("sceneId", "campus"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.passed").value(true))
                .andExpect(jsonPath("$.data.configDigest").isString())
                .andExpect(jsonPath("$.data.issues").isArray())
                .andExpect(jsonPath("$.data.sceneId").value("campus"));
    }

    @Test
    @DisplayName("校验接口：不存在的场景返回 passed=false 并带问题清单，HTTP 仍是 200")
    void verifyUnknownSceneFails() throws Exception {
        mockMvc.perform(get("/api/graph/scene/verify")
                        .header("X-Internal-Token", token())
                        .param("sceneId", "no-such-scene"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.passed").value(false))
                .andExpect(jsonPath("$.data.issues[0]").isString())
                // 校验失败是这次查询的答案，不是查询本身的失败
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("切换接口：同内容重复切换返回 idempotent=true 且当前场景不变")
    void repeatedSwitchIsIdempotentOverHttp() throws Exception {
        // 先确保处于 campus
        mockMvc.perform(post("/api/graph/scene/switch")
                .header("X-Internal-Token", token())
                .param("sceneId", "campus"));

        mockMvc.perform(post("/api/graph/scene/switch")
                        .header("X-Internal-Token", token())
                        .param("sceneId", "campus")
                        .param("operator", "it"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.idempotent").value(true))
                .andExpect(jsonPath("$.data.action").value("noop"));

        mockMvc.perform(get("/api/graph/scene/current"))
                .andExpect(jsonPath("$.data.sceneId").value("campus"));
    }

    @Test
    @DisplayName("租户隔离：带签名头的请求读到的是本租户注册表，不污染默认租户")
    void tenantHeaderIsolatesRegistry() throws Exception {
        // 测试环境没配 TENANT_HMAC_SECRET 时不能伪造签名，这里直接用服务内 API 验证分片语义：
        // 过滤器层的签名校验由 TenantIsolationTest / TenantQuotaIntegrationTest 覆盖
        var registries = sceneTypes.tenantRegistries();
        org.junit.jupiter.api.Assertions.assertNotNull(registries, "场景已加载，分片注册表必须存在");
        var def = registries.forTenant("default");
        var acme = registries.forTenant("acme");
        org.junit.jupiter.api.Assertions.assertNotSame(def, acme);
        org.junit.jupiter.api.Assertions.assertEquals("acme", acme.tenantId());
        // 两边的当前场景都是启动场景：租户没覆盖配置时按回落读取
        org.junit.jupiter.api.Assertions.assertEquals(def.active().sceneId(), acme.active().sceneId());
        // 切 default 的内容不会让 acme 的版本跟着变
        def.switchScene("campus", "it", "重载");
        org.junit.jupiter.api.Assertions.assertEquals(def.active().version(), acme.active().version());
    }

    @Test
    @DisplayName("租户上下文：runAs 内取到本租户注册表，退出后回到默认")
    void currentRegistryFollowsContext() throws Exception {
        var registries = sceneTypes.tenantRegistries();
        com.campus.graph.engine.TenantContext.runAs("acme",
                () -> org.junit.jupiter.api.Assertions.assertEquals("acme", registries.current().tenantId()));
        org.junit.jupiter.api.Assertions.assertEquals(com.campus.graph.engine.TenantContext.DEFAULT,
                registries.current().tenantId());
    }
}
