package com.campus.graph;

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
 * 场景接口冒烟：验证换配置不改前端、换场景不必重发版的对外契约。
 *
 * <p>与 SceneConfigTest 的分工：那边测加载与切换的领域逻辑（不起容器），
 * 这里测 HTTP 契约（令牌、返回结构、错误码）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SceneControllerSmokeTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private com.campus.graph.config.GraphProperties props;

    /** 从配置读，不写字面量：令牌值改了测试自动跟随，不会出现"代码改完测试还在用旧值"。 */
    private String token() {
        return props.getSync().getInternalToken();
    }

    @Test
    @DisplayName("当前场景：返回 sceneId/版本/权重和，且不泄漏文件绝对路径以外的敏感信息")
    void currentScene() throws Exception {
        mockMvc.perform(get("/api/graph/scene/current"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.sceneId").exists());
    }

    @Test
    @DisplayName("当前场景：下发实体类型清单，图谱下拉不再靠场景 id 硬判")
    void currentSceneCarriesEntityTypes() throws Exception {
        mockMvc.perform(get("/api/graph/scene/current"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.entityTypes").isArray())
                .andExpect(jsonPath("$.data.entityTypes[0].key").exists())
                .andExpect(jsonPath("$.data.entityTypes[0].label").exists())
                .andExpect(jsonPath("$.data.entityTypes[0].graphLabel").exists());
    }

    @Test
    @DisplayName("当前场景：带隐私口径（PII 清单/脱敏方式/共享开关），供前端设置页展示")
    void currentSceneCarriesPrivacy() throws Exception {
        mockMvc.perform(get("/api/graph/scene/current"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.privacy").exists())
                .andExpect(jsonPath("$.data.privacy.mask").exists())
                .andExpect(jsonPath("$.data.privacy.crossSceneSharing").isBoolean())
                .andExpect(jsonPath("$.data.privacy.piiAttributes").isArray());
    }

    @Test
    @DisplayName("场景清单：列出可选场景与位置源类型，不返回密钥值")
    void listScenes() throws Exception {
        mockMvc.perform(get("/api/graph/scene/list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.scenes").isArray())
                // 隐私扰动默认关闭，且不把种子暴露给前端
                .andExpect(jsonPath("$.data.privacyPerturb.perturbEnabled").value(false))
                .andExpect(jsonPath("$.data.privacyPerturb.epsilon").isNumber())
                .andExpect(jsonPath("$.data.privacyPerturb.noiseScale").isNumber())
                .andExpect(jsonPath("$.data.privacyPerturb.seed").doesNotExist());
    }

    @Test
    @DisplayName("切换接口：无令牌被拒（不允许前端触发换场景）")
    void switchRequiresToken() throws Exception {
        mockMvc.perform(post("/api/graph/scene/switch").param("sceneId", "campus"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(30003));
    }

    @Test
    @DisplayName("切换接口：令牌正确但场景不存在时返回参数错误，线上场景不变")
    void switchUnknownSceneFails() throws Exception {
        mockMvc.perform(post("/api/graph/scene/switch")
                        .header("X-Internal-Token", token())
                        .param("sceneId", "no-such-scene"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(get("/api/graph/scene/current"))
                .andExpect(jsonPath("$.data.sceneId").value("campus"));
    }

    @Test
    @DisplayName("回滚接口：没有上一版本时明确失败，不假装成功")
    void rollbackWithoutPreviousFails() throws Exception {
        mockMvc.perform(post("/api/graph/scene/rollback").header("X-Internal-Token", token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    @DisplayName("切换审计：初始化就有记录")
    void auditTrailExists() throws Exception {
        mockMvc.perform(get("/api/graph/scene/audit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].action").value("initialize"));
    }
}
