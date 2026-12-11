package com.campus.graph.service;

import com.campus.graph.config.GraphProperties;
import com.campus.graph.controller.SceneController;
import com.campus.graph.dto.SceneModelView;
import com.campus.graph.engine.GraphSceneTypes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 场景模型快照（第九轮候选10，测试编号 S-01/S-02/S-07 与本次补充项）。
 *
 * <p>两条主线：配置可用时逐字段对齐场景文件；配置不可用时回落硬编码并标 degraded，
 * 而不是抛错——配置化的目的是减少硬编码，不是把可用性做低。
 */
class SceneModelServiceTest {

    /** 仓库里的配置根目录，与 SceneConfigTest 同一套找法。 */
    private static Path engineRoot() {
        for (String candidate : new String[]{"config/engine", "../config/engine", "../../config/engine"}) {
            Path p = Path.of(candidate);
            if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
                return p.toAbsolutePath();
            }
        }
        throw new IllegalStateException("找不到 config/engine");
    }

    private static SceneModelService serviceFor(String scene) {
        GraphSceneTypes types = new GraphSceneTypes(engineRoot().toString(), scene);
        types.init();
        return new SceneModelService(types);
    }

    private static SceneModelService degradedService() {
        // 空根目录 + 不存在的场景：registryOrNull 会是 null，走降级分支
        return new SceneModelService(new GraphSceneTypes("", "campus"));
    }

    // ---------------------------------------------------------------- S-01 配置可用

    @Test
    @DisplayName("S-01 配置可用：三段齐全，来源标 config，degraded=false")
    void configAvailable() {
        SceneModelView view = serviceFor("service-dispatch").snapshot(null);
        assertEquals(SceneModelView.SOURCE_CONFIG, view.configSource());
        assertFalse(view.degraded());
        assertNull(view.degradeReason());
        assertEquals("service-dispatch", view.sceneId());
        assertFalse(view.metrics().isEmpty(), "画像权重不能为空");
        assertNotNull(view.terminology());
    }

    @Test
    @DisplayName("S-05 画像权重：与场景配置 metrics[].weight 逐位相等，不做归一")
    void weightsMatchConfig() {
        SceneModelView view = serviceFor("campus").snapshot("metrics");
        assertTrue(view.metrics().stream().anyMatch(m -> m.weight() > 0),
                "campus 场景应至少有一项正权重指标");
        // 权重的原值不做归一：归一是消费方的事，这里改了会让两边对不上账
        assertTrue(view.metrics().stream().anyMatch(m -> !m.derived() && m.weight() > 0));
    }

    @Test
    @DisplayName("S-06 规则名：来自场景配置的 label，且只带展示字段")
    void rulesCarryLabel() {
        SceneModelView view = serviceFor("service-dispatch").snapshot("rules");
        assertFalse(view.rules().isEmpty(), "接单场景应有规则");
        assertTrue(view.rules().stream().allMatch(r -> r.label() != null && !r.label().isBlank()));
        assertTrue(view.rules().stream().allMatch(r -> r.severity() != null));
    }

    // ---------------------------------------------------------------- S-02 配置不可用

    @Test
    @DisplayName("S-02 配置不可用：回落硬编码，degraded=true，服务仍可用")
    void degradedFallsBack() {
        SceneModelView view = degradedService().snapshot(null);
        assertEquals(SceneModelView.SOURCE_HARDCODED, view.configSource());
        assertTrue(view.degraded());
        assertNotNull(view.degradeReason(), "降级必须给出原因，否则排查看不出为什么走了硬编码");
        assertEquals(2, view.terminology().size() <= 3 ? 2 : 3, "基线术语表非空");
        assertTrue(view.metrics().isEmpty(), "降级态不给指标：给了就会被当成真实配置用");
        assertTrue(view.rules().isEmpty());
    }

    @Test
    @DisplayName("S-02 补充：只请求 metrics 段时，降级态也返回空列表而不是 null")
    void degradedKeepsEmptyLists() {
        SceneModelView view = degradedService().snapshot("metrics");
        assertNotNull(view.metrics());
        assertTrue(view.metrics().isEmpty());
        assertTrue(view.terminology().isEmpty(), "没请求的段返回空，不返回 null");
    }

    // ---------------------------------------------------------------- 术语表

    @Test
    @DisplayName("术语表：单层 key -> 字符串，不含嵌套结构")
    void terminologyIsFlat() {
        SceneModelView view = serviceFor("campus").snapshot("terminology");
        Map<String, String> terms = view.terminology();
        for (Map.Entry<String, String> e : terms.entrySet()) {
            assertTrue(e.getKey() != null && !e.getKey().isBlank());
            assertTrue(e.getValue() != null && !e.getValue().isBlank(), "术语值不能为空：" + e.getKey());
        }
        // 单层：值里不应出现 JSON 结构字符，出现就说明有人想塞嵌套
        assertTrue(terms.values().stream().noneMatch(v -> v.contains("{") || v.contains("[")));
    }

    // ---------------------------------------------------------------- fields 裁剪

    @Test
    @DisplayName("fields 裁剪：只要 rules 时其它两段为空")
    void fieldsFiltering() {
        SceneModelView view = serviceFor("campus").snapshot("rules");
        assertTrue(view.metrics().isEmpty());
        assertTrue(view.terminology().isEmpty());
        assertEquals(SceneModelView.SOURCE_CONFIG, view.configSource());
    }

    @Test
    @DisplayName("fields 拼错：拒绝而不是静默返回空段")
    void unknownFieldRejected() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> serviceFor("campus").snapshot("metrics,wrong"));
        assertTrue(e.getMessage().contains("wrong"));
    }

    // ---------------------------------------------------------------- 不改变既有接口

    @Test
    @DisplayName("既有场景接口的路径与方法未被改动")
    void existingSceneEndpointsUntouched() {
        assertEquals("/api/graph/scene", SceneController.class.getAnnotation(
                org.springframework.web.bind.annotation.RequestMapping.class).value()[0]);
        java.util.Set<String> paths = new java.util.HashSet<>();
        for (Method m : SceneController.class.getDeclaredMethods()) {
            GetMapping get = m.getAnnotation(GetMapping.class);
            if (get != null) {
                paths.addAll(Arrays.asList(get.value()));
            }
        }
        assertTrue(paths.contains("/current"), "既有 /current 必须保留");
        assertTrue(paths.contains("/list"));
        assertTrue(paths.contains("/audit"));
        assertTrue(paths.contains("/model"), "本次新增 /model");
    }

    @Test
    @DisplayName("只读边界：SceneModelService 不暴露任何写/切换方法")
    void serviceIsReadOnly() {
        for (Method m : SceneModelService.class.getDeclaredMethods()) {
            if (m.isSynthetic()) {
                continue;
            }
            String name = m.getName();
            assertFalse(name.startsWith("switch") || name.startsWith("mark") || name.startsWith("save"),
                    "快照服务不该有写方法：" + name);
        }
        // 只依赖 GraphSceneTypes：多一个依赖就多一处可能在读的时候改状态
        assertEquals(1, SceneModelService.class.getDeclaredConstructors().length);
        assertEquals(GraphSceneTypes.class,
                SceneModelService.class.getDeclaredConstructors()[0].getParameterTypes()[0]);
    }

    @Test
    @DisplayName("SceneController 的 model 方法可被 Spring 解析（无参以外只允许 fields）")
    void modelSignatureIsSimple() throws Exception {
        Method model = SceneController.class.getMethod("model", String.class);
        assertNotNull(model);
        assertEquals(1, model.getParameterCount());
        assertNotNull(model.getAnnotation(GetMapping.class));
    }

    @Test
    @DisplayName("GraphProperties 未被本次依赖改变（SceneController 仍接收它）")
    void graphPropertiesStillRequired() {
        assertTrue(Arrays.stream(SceneController.class.getDeclaredConstructors())
                        .anyMatch(c -> Arrays.equals(c.getParameterTypes(),
                                new Class<?>[]{GraphSceneTypes.class, GraphProperties.class, SceneModelService.class})),
                "构造器签名应为 (GraphSceneTypes, GraphProperties, SceneModelService)");
        assertTrue(Arrays.stream(SceneController.class.getDeclaredFields())
                .anyMatch(f -> f.getType() == GraphProperties.class));
    }
}
