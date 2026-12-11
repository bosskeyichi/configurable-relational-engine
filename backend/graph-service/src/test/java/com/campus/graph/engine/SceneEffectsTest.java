package com.campus.graph.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事件 effects 到图变化的映射测试。
 *
 * <p>P4 把事件写入口径搬进配置，这一层验证配置真的描述了完整闭环：
 * 关系何时建立、何时带时间窗关闭、属性写到哪个实例。加载期只校验结构，
 * 这些语义断言补上加载器覆盖不到的部分。
 */
class SceneEffectsTest {

    private static Path engineRoot() {
        Path p = Path.of("config/engine");
        if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
            return p.toAbsolutePath();
        }
        p = Path.of("..", "config", "engine");
        if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
            return p.toAbsolutePath();
        }
        return Path.of("..", "..", "config", "engine").toAbsolutePath();
    }

    private static SceneModel load(String sceneId) {
        return new SceneConfigLoader(engineRoot()).load("default", sceneId);
    }

    private static SceneModel.EventTypeDef event(SceneModel scene, String key) {
        return scene.eventByKey(key).orElseThrow(() -> new AssertionError("缺少事件: " + key));
    }

    private static List<SceneModel.EffectDef> ofKind(SceneModel.EventTypeDef e, String kind) {
        return e.effects().stream().filter(x -> kind.equals(x.kind())).collect(Collectors.toList());
    }

    @Test
    @DisplayName("接单场景：五条任务事件各写一次 status，形成发布到评价的状态闭环")
    void dispatchStatusLifecycle() {
        SceneModel scene = load("service-dispatch");
        for (String key : List.of("TASK_PUBLISHED", "TASK_ACCEPTED", "TASK_COMPLETED", "TASK_CANCELLED")) {
            List<SceneModel.EffectDef> status = ofKind(event(scene, key), "attribute.set").stream()
                    .filter(x -> "status".equals(x.key()) && "task".equals(x.entity()))
                    .collect(Collectors.toList());
            assertEquals(1, status.size(), key + " 应恰好写一次 status");
            assertEquals("$.taskId", status.get(0).instance());
        }
        assertTrue(ofKind(event(scene, "REVIEW_SUBMITTED"), "attribute.set").stream()
                .anyMatch(x -> "stars".equals(x.key())));
    }

    @Test
    @DisplayName("接单场景：任务发布写 LOCATED_AT，完成用 relation.close 保留时间窗")
    void dispatchRelationWindow() {
        SceneModel scene = load("service-dispatch");
        SceneModel.EffectDef located = ofKind(event(scene, "TASK_PUBLISHED"), "relation.upsert").stream()
                .filter(x -> "LOCATED_AT".equals(x.relation())).findFirst().orElseThrow();
        assertEquals("$.taskId", located.from());
        assertEquals("$.areaCode", located.to());
        assertTrue(scene.relationByKey("LOCATED_AT").isPresent());

        SceneModel.EffectDef close = ofKind(event(scene, "TASK_COMPLETED"), "relation.close").stream()
                .filter(x -> "ACCEPTS".equals(x.relation())).findFirst().orElseThrow();
        assertFalse(close.closeWithoutEnd(), "关闭边必须带 validTo，不能靠删边丢历史");
        assertEquals("$.finishedAt", close.validTo());
    }

    @Test
    @DisplayName("位置场景：围栏进出用同一关系的 upsert/close 维护 validFrom/validTo")
    void locationGeofenceWindow() {
        SceneModel scene = load("location-service");
        SceneModel.EffectDef enter = ofKind(event(scene, "GEOFENCE_ENTER"), "relation.upsert").stream()
                .filter(x -> "LOCATED_IN".equals(x.relation())).findFirst().orElseThrow();
        assertEquals("$.occurredAt", enter.validFrom());
        SceneModel.EffectDef exit = ofKind(event(scene, "GEOFENCE_EXIT"), "relation.close").stream()
                .filter(x -> "LOCATED_IN".equals(x.relation())).findFirst().orElseThrow();
        assertEquals("$.occurredAt", exit.validTo());
        assertFalse(exit.closeWithoutEnd());
    }

    @Test
    @DisplayName("位置场景：位置上报写骑手经纬度与设备状态，均带实例定位")
    void locationPositionAttributes() {
        SceneModel scene = load("location-service");
        List<SceneModel.EffectDef> sets = ofKind(event(scene, "POSITION_REPORT"), "attribute.set");
        for (String key : List.of("lng", "lat", "reportGapSeconds")) {
            assertTrue(sets.stream().anyMatch(x -> key.equals(x.key()) && "courier".equals(x.entity())),
                    "courier." + key + " 应由位置上报写入");
        }
        for (String key : List.of("batteryPct", "fixAccuracyM")) {
            assertTrue(sets.stream().anyMatch(x -> key.equals(x.key()) && "device".equals(x.entity())),
                    "device." + key + " 应由位置上报写入");
        }
        assertTrue(sets.stream().allMatch(x -> x.instance() != null && !x.instance().isBlank()));
    }

    @Test
    @DisplayName("位置场景：派单与送达成对维护 ASSIGNED_TO 并写履约属性")
    void locationOrderLifecycle() {
        SceneModel scene = load("location-service");
        assertNotNull(ofKind(event(scene, "ORDER_ASSIGNED"), "relation.upsert").stream()
                .filter(x -> "ASSIGNED_TO".equals(x.relation())).findFirst().orElseThrow().validFrom());
        SceneModel.EffectDef close = ofKind(event(scene, "ORDER_DELIVERED"), "relation.close").stream()
                .filter(x -> "ASSIGNED_TO".equals(x.relation())).findFirst().orElseThrow();
        assertEquals("$.occurredAt", close.validTo());
        Set<String> keys = ofKind(event(scene, "ORDER_DELIVERED"), "attribute.set").stream()
                .map(SceneModel.EffectDef::key).collect(Collectors.toSet());
        assertTrue(keys.containsAll(Set.of("deliveredAt", "costSeconds", "pathLengthM", "straightDistanceM")));
    }

    @Test
    @DisplayName("抽象层约束：三场景所有属性/指标写入都必须带 instance")
    void everyWriteHasInstance() {
        for (String id : List.of("campus", "service-dispatch", "service-errand", "location-service")) {
            SceneModel scene = load(id);
            for (SceneModel.EventTypeDef e : scene.events()) {
                for (SceneModel.EffectDef x : e.effects()) {
                    if ("attribute.set".equals(x.kind()) || "attribute.delta".equals(x.kind())
                            || "metric.observe".equals(x.kind())) {
                        assertTrue(x.instance() != null && !x.instance().isBlank(),
                                id + "/" + e.key() + " 的写入缺少 instance");
                    }
                }
            }
        }
    }
}
