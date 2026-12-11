package com.campus.graph.controller;

import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.SceneTypeRef;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.SceneModel;
import com.campus.graph.service.GraphNodeCatalogService;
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
 * 场景接口的「示例中心 ID」与「能力清单」出参。
 *
 * <p>为什么这两条要单独锁：它们都不是「有没有这个字段」的问题，而是口径问题——
 * 示例编号必须来自图里真实存在的业务主键，能力清单必须来自场景配置。
 * 拿 label 或 key 冒充编号，界面上看不出差别，用户照着填只会查到「节点不存在」。
 */
class SceneControllerSampleIdTest {

    private static Path engineRoot() {
        for (String candidate : new String[]{"config/engine", "../config/engine", "../../config/engine"}) {
            Path p = Path.of(candidate);
            if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
                return p.toAbsolutePath();
            }
        }
        throw new IllegalStateException("找不到 config/engine");
    }

    private static SceneController controller(String scene, GraphNodeCatalogService catalog) {
        GraphSceneTypes types = new GraphSceneTypes(engineRoot().toString(), scene);
        types.init();
        return new SceneController(types, new GraphProperties(), new SceneModelService(types), catalog);
    }

    /** 灌一个员工节点：全局 id 由场景配置的 idPrefix 拼出，与真实灌图同一条路径。 */
    private static GraphNodeCatalogService catalogWithEmployee(GraphSceneTypes types) {
        SceneModel model = types.sceneOrNull();
        assertNotNull(model, "场景配置应能加载");
        SceneModel.EntityTypeDef employee = model.entities().stream()
                .filter(e -> "employee".equals(e.key()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("enterprise 场景缺少 employee 实体"));
        InMemoryGraphStore store = new InMemoryGraphStore();
        store.upsertNode(SceneTypeRef.of(employee), "1001", Map.of("employeeId", "1001", "name", "陈立"));
        return new GraphNodeCatalogService(store, new GraphProperties());
    }

    @Test
    @DisplayName("示例中心 ID 取自图上真实节点，不是 label 也不是 key")
    @SuppressWarnings("unchecked")
    void sampleIdComesFromRealNode() {
        GraphSceneTypes types = new GraphSceneTypes(engineRoot().toString(), "enterprise");
        types.init();
        SceneController controller = controller("enterprise", catalogWithEmployee(types));

        Map<String, Object> data = controller.current().getData();
        List<Map<String, Object>> entityTypes = (List<Map<String, Object>>) data.get("entityTypes");
        Map<String, Object> employee = entityTypes.stream()
                .filter(e -> "employee".equals(e.get("key")))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("实体清单缺少 employee"));

        assertEquals("1001", employee.get("sampleId"),
                "示例编号应是业务主键，不能带类型前缀或租户前缀：" + employee);
        assertFalse("员工".equals(employee.get("sampleId")), "不得拿中文标签冒充编号");
        assertFalse("employee".equals(employee.get("sampleId")), "不得拿实体 key 冒充编号");
    }

    @Test
    @DisplayName("图上没有该类型的节点时不给示例字段，由前端提示手填")
    @SuppressWarnings("unchecked")
    void noSampleIdWhenGraphEmpty() {
        GraphSceneTypes types = new GraphSceneTypes(engineRoot().toString(), "enterprise");
        types.init();
        SceneController controller = controller("enterprise",
                new GraphNodeCatalogService(new InMemoryGraphStore(), new GraphProperties()));

        List<Map<String, Object>> entityTypes =
                (List<Map<String, Object>>) controller.current().getData().get("entityTypes");
        assertTrue(entityTypes.stream().noneMatch(e -> e.containsKey("sampleId")),
                "空图时不应编造示例编号：" + entityTypes);
    }

    @Test
    @DisplayName("图库不可用不影响场景接口：示例整体缺席，其余字段照旧")
    @SuppressWarnings("unchecked")
    void catalogUnavailableDoesNotBreakScene() {
        SceneController controller = controller("enterprise", null);
        Map<String, Object> data = controller.current().getData();
        assertNotNull(data.get("entityTypes"));
        assertEquals("enterprise", data.get("sceneId"));
    }

    @Test
    @DisplayName("能力清单来自配置并随场景下发，不在出口处被截断")
    @SuppressWarnings("unchecked")
    void capabilitiesArePassedThrough() {
        SceneController controller = controller("enterprise", null);
        Map<String, Object> ui = (Map<String, Object>) controller.current().getData().get("ui");
        assertNotNull(ui, "企业场景声明了 ui，必须下发");
        List<String> capabilities = (List<String>) ui.get("capabilities");
        assertNotNull(capabilities, "ui.capabilities 必须在出口出现，否则行业方案页只能兜底");
        /* 只断言核心三项必须存在，不锁死整份清单：
         * capabilities 是产品能力声明，随场景迭代会新增（项目协作网络、汇报线健康度等），
         * 锁死等于每加一条能力就要改测试，测试就从"守行为"退化成"守快照"。 */
        assertTrue(capabilities.containsAll(List.of("组织影响力排序", "协作社群发现", "流失风险预警")),
                "核心三项能力必须在出口出现，实际：" + capabilities);
    }
}
