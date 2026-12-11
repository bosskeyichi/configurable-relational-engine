package com.campus.graph.controller;

import com.campus.graph.config.GraphProperties;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.service.SceneModelService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code GET /api/graph/scene/current} 的出参契约（docs/API契约.md 4.8）。
 *
 * <p>为什么不起容器：这两条断言讲的是「字段给没给、口径对不对」，与鉴权、序列化无关。
 * 起 Spring 上下文只会把失败原因埋进一堆 Bean 初始化日志里。
 */
class SceneControllerContractTest {

    private static Path engineRoot() {
        for (String candidate : new String[]{"config/engine", "../config/engine", "../../config/engine"}) {
            Path p = Path.of(candidate);
            if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
                return p.toAbsolutePath();
            }
        }
        throw new IllegalStateException("找不到 config/engine");
    }

    private static SceneController controllerFor(String scene, String root) {
        GraphSceneTypes types = new GraphSceneTypes(root, scene);
        types.init();
        return new SceneController(types, new GraphProperties(), new SceneModelService(types));
    }

    /**
     * 不调 init()：装配点没跑过时 registryOrNull 返回 null，这正是「配置没读到」的形态。
     * 不用空根目录去凑——resolveRoot 会退回仓库内相对路径，那样测到的其实是配置可用分支。
     */
    private static SceneController uninitializedController() {
        GraphSceneTypes types = new GraphSceneTypes("", "campus");
        return new SceneController(types, new GraphProperties(), new SceneModelService(types));
    }

    @Test
    @DisplayName("配置可用：file 回相对路径，不透出部署目录")
    @SuppressWarnings("unchecked")
    void fileIsRelativeToEngineRoot() {
        Map<String, Object> data = controllerFor("campus", engineRoot().toString()).current().getData();
        String file = String.valueOf(data.get("file"));
        assertTrue(file.contains("scenes/campus.json"), "应指向场景文件本身：" + file);
        assertFalse(file.matches("^[A-Za-z]:.*"), "不得回盘符绝对路径：" + file);
        assertFalse(file.startsWith("/"), "不得回 POSIX 绝对路径：" + file);
    }

    @Test
    @DisplayName("账号绑定场景：摘要返回自己场景，无声明时跟随全局激活场景")
    @SuppressWarnings("unchecked")
    void boundSceneOverridesActiveScene() {
        SceneController controller = controllerFor("campus", engineRoot().toString());

        Map<String, Object> global = controller.current().getData();
        assertEquals("campus", global.get("sceneId"),
                "没有 X-User-Scene 时（管理员/运维）必须跟随全局激活场景");

        /* 员工账号带 X-User-Scene=enterprise 时，摘要必须是企业。
         * 前端拿这个接口渲染菜单（学生端/员工端/医护端）、persona 与页面术语；
         * 返回 campus 会出现「页面标题企业、术语用院系」的混搭。 */
        Map<String, Object> bound = controller.current("enterprise").getData();
        assertEquals("enterprise", bound.get("sceneId"),
                "绑定场景的账号必须拿到自己的场景：" + bound.get("sceneId"));
        assertFalse("campus".equals(bound.get("sceneId")), "不得回落全局激活场景");
    }

    @Test
    @DisplayName("配置缺失：降级分支给全字段并标 degraded，前端不必按场景 id 猜")
    @SuppressWarnings("unchecked")
    void degradedKeepsContractShape() {
        Map<String, Object> data = uninitializedController().current().getData();

        assertEquals("enums", data.get("source"));
        assertEquals(Boolean.TRUE, data.get("degraded"), "降级必须能被子系统识别，否则会被当成配置");
        assertNotNull(data.get("degradeReason"));

        List<Map<String, Object>> entityTypes = (List<Map<String, Object>>) data.get("entityTypes");
        assertNotNull(entityTypes, "降级也要给实体清单：少了它图谱页下拉会退成空白");
        assertFalse(entityTypes.isEmpty());
        assertTrue(entityTypes.stream().anyMatch(e -> "student".equals(e.get("key"))),
                "实体 key 口径要与配置一致：" + entityTypes);
        assertTrue(entityTypes.stream().allMatch(e -> e.get("graphLabel") != null));

        // 能力清单同样要在，否则前端 allowsAbility 一律为 false，跑腿/接单入口被静默藏掉
        assertNotNull(data.get("abilities"));
        assertTrue(((List<?>) data.get("abilities")).isEmpty(), "枚举基线下没有叠加能力");
        assertNotNull(data.get("composedFrom"));
        assertEquals(entityTypes.size(), data.get("entityCount"), "计数必须与清单同源");
    }
}
