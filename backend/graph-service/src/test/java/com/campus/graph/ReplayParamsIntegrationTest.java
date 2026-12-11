package com.campus.graph;

import com.campus.graph.config.GraphProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/**
 * 回放三参数的 HTTP 层端到端验证（R-01 / R-04 + 联动出参形状）。
 *
 * <p>为什么用 {@code @SpringBootTest} + MockMvc 而不是起独立进程打 curl：
 * 走到 MockMvc 的请求已经过完整的过滤器链、参数绑定、控制器与真实服务实现，
 * 与外部 curl 打的是同一条链路；而独立进程在沙箱里会被父命令结束时回收，
 * 探测时序不可控——「服务没起来」和「参数没生效」在结果上长得一样。
 *
 * <p>为什么这些断言不能只靠单元测试：单元测试直接调 service，跳过了
 * {@code ReplayRequest} 解析、互斥校验的位置（是否在副作用之前）、
 * 以及「全 false 时响应体不含 linkage」这类只在序列化后可见的性质。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReplayParamsIntegrationTest {

    private static final String PATH = "/api/graph/admin/replay";
    private static final String WINDOW =
            "\"from\":\"2026-11-20T00:00:00+08:00\",\"to\":\"2026-11-25T23:59:59+08:00\"";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private GraphProperties props;

    private String token() {
        return props.getSync().getInternalToken();
    }

    /**
     * 用 campus 场景：test profile 下激活的是它（service-dispatch 会被 40001 拒绝并提示可选场景）。
     *
     * <p>这个细节本身就值得记一笔：回放的 sceneId 必须与当前激活场景一致，
     * 写测试时按「场景包名」猜会被拒。用激活场景而非硬编码另一个，才能验到真实路径。
     */
    private static String body(String extra) {
        return "{\"sceneId\":\"campus\"," + WINDOW + extra + "}";
    }

    @Test
    @DisplayName("R-06 无令牌仍是 30003（联动参数不改变鉴权口径）")
    void noTokenRejected() throws Exception {
        mockMvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(body(",\"mode\":\"dry-run\"")))
                .andExpect(jsonPath("$.code").value(30003));
    }

    @Test
    @DisplayName("R-04 dry-run + recomputeAfter 在 HTTP 层被拒绝为 40001")
    void dryRunWithRecomputeRejected() throws Exception {
        mockMvc.perform(post(PATH).header("X-Internal-Token", token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(",\"mode\":\"dry-run\",\"recomputeAfter\":true")))
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    @DisplayName("R-01 三参数全 false：响应与改造前一致，不含 linkage 字段")
    void defaultBehaviourUnchanged() throws Exception {
        MvcResult result = mockMvc.perform(post(PATH).header("X-Internal-Token", token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(",\"mode\":\"dry-run\"")))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.mode").value("dry-run"))
                .andExpect(jsonPath("$.data.scanned").exists())
                .andExpect(jsonPath("$.data.items").exists())
                .andReturn();

        String json = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(json.contains("\"linkage\""),
                "三个联动参数全 false 时响应体不得出现 linkage——既有调用方拿到的响应要一个字节都不变");
        assertFalse(json.contains("\"positionSource\""), json.substring(0, Math.min(200, json.length())));
    }

    @Test
    @DisplayName("R-03 bindAlertStore=true 时出参出现 linkage.alertStore 及其计数")
    void alertStoreLinkageAppears() throws Exception {
        mockMvc.perform(post(PATH).header("X-Internal-Token", token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(",\"mode\":\"dry-run\",\"bindAlertStore\":true")))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.linkage.alertStore").exists())
                .andExpect(jsonPath("$.data.linkage.alertStore.enqueued").exists())
                .andExpect(jsonPath("$.data.linkage.alertStore.attempted").exists())
                .andExpect(jsonPath("$.data.linkage.alertStore.skippedNoSubject").exists());
    }

    @Test
    @DisplayName("R-02 bindPositionSource=true 且位置源可用时放行并回源类型")
    void positionSourceLinkageAppears() throws Exception {
        MvcResult result = mockMvc.perform(post(PATH).header("X-Internal-Token", token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(",\"mode\":\"dry-run\",\"bindPositionSource\":true")))
                .andExpect(jsonPath("$.data.linkage.positionSource.available").value(true))
                .andReturn();

        String json = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(json.contains("\"kind\""), "要回源类型，运维才知道校验的是哪个源");
    }

    @Test
    @DisplayName("R-05 apply + recomputeAfter 放行，重算未接入时如实标 unavailable")
    void recomputeLinkageHonest() throws Exception {
        MvcResult result = mockMvc.perform(post(PATH).header("X-Internal-Token", token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(",\"mode\":\"apply\",\"recomputeAfter\":true")))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.linkage.recompute.status").value("unavailable"))
                .andReturn();

        String json = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(json.contains("未接入"), "未接入必须给出原因，不能只给一个状态码：" + json);
    }
}
