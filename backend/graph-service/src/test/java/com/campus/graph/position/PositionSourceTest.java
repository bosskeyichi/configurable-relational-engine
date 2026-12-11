package com.campus.graph.position;

import com.campus.graph.engine.SceneConfigLoader;
import com.campus.graph.engine.SceneModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 位置源测试。
 *
 * <p>覆盖 docs/第二轮执行器设计.md §6.3 的 P-01 至 P-07，另加场景接线与载荷转换：
 * 位置源真正的问题不在坐标算法，而在"接上场景后字段对不上"和"缺密钥时悄悄降级"。
 */
class PositionSourceTest {

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-11-26T10:00:00Z"), ZoneOffset.UTC);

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

    private static PositionFix fix(String deviceId, double lng, double lat, Instant at) {
        return new PositionFix(deviceId, "CO5001", lng, lat, 6.2d, 8, 82d, at);
    }

    @Test
    @DisplayName("P-01 模拟源同种子两次 poll 的坐标序列完全一致")
    void sameSeedSameTrack() {
        SimulatedPositionSource.Config config = new SimulatedPositionSource.Config(
                20261126L, 3, 20, 1.5, 10, 116.3975, 39.9087);
        List<String> first = tracks(SimulatedPositionSource.of(config, FIXED));
        List<String> second = tracks(SimulatedPositionSource.of(config, FIXED));
        assertEquals(first, second, "同种子必须产出同一串坐标，否则演示与断言都不可复现");
        assertFalse(first.isEmpty());
    }

    @Test
    @DisplayName("P-02 换种子后轨迹不同，证明种子真的参与计算")
    void differentSeedDifferentTrack() {
        SimulatedPositionSource.Config a = new SimulatedPositionSource.Config(
                20261126L, 3, 20, 1.5, 10, 116.3975, 39.9087);
        SimulatedPositionSource.Config b = new SimulatedPositionSource.Config(
                20261127L, 3, 20, 1.5, 10, 116.3975, 39.9087);
        assertNotEquals(tracks(SimulatedPositionSource.of(a, FIXED)), tracks(SimulatedPositionSource.of(b, FIXED)));
    }

    @Test
    @DisplayName("P-03 poll 返回条数不超过 batchSize，且可为 0")
    void batchSizeIsUpperBound() {
        SimulatedPositionSource source = SimulatedPositionSource.of(
                new SimulatedPositionSource.Config(20261126L, 5, 20, 1.5, 10, 116.3975, 39.9087), FIXED);
        assertEquals(2, source.poll(2).size());
        assertEquals(5, source.poll(10).size(), "设备数少于 batchSize 时按设备数返回");
        assertEquals(0, source.poll(0).size());
        assertEquals(0, source.poll(-1).size());
    }

    @Test
    @DisplayName("P-04 kind=mock 是旧名，归一为 simulate 后仍可用")
    void legacyMockAliasNormalized() {
        assertEquals("simulate", PositionSourceFactory.normalizeKind("mock"));
        assertEquals("simulate", PositionSourceFactory.normalizeKind(" MOCK "));
        assertEquals("simulate", PositionSourceFactory.normalizeKind(null));
        assertEquals("simulate", PositionSourceFactory.normalizeKind(""));
        assertEquals("amap", PositionSourceFactory.normalizeKind("amap"));
        PositionSource source = PositionSourceFactory.create("mock", "AMAP_KEY", null, FIXED);
        assertEquals("simulate", source.kind());
        assertTrue(source.available());
    }

    @Test
    @DisplayName("P-05 kind=amap 缺密钥直接失败，消息含环境变量名且不退回模拟源")
    void amapWithoutKeyFails() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new AmapPositionSource("AMAP_KEY", null));
        assertTrue(e.getMessage().contains("AMAP_KEY"), e.getMessage());
        assertThrows(IllegalStateException.class, () -> new AmapPositionSource("AMAP_KEY", "  "));
        // 配置路径同样要抛，不能悄悄换成模拟源
        assertThrows(IllegalStateException.class,
                () -> PositionSourceFactory.create("amap", "AMAP_TEST_KEY_ABSENT", null, FIXED));
    }

    @Test
    @DisplayName("P-06 kind=custom 无 SPI 实现时失败，消息指向登记文件")
    void customWithoutImplementationFails() {
        IllegalStateException e = assertThrows(IllegalStateException.class, CustomPositionSource::load);
        assertTrue(e.getMessage().contains("META-INF/services"), e.getMessage());
        assertThrows(IllegalStateException.class,
                () -> PositionSourceFactory.create("custom", "AMAP_KEY", null, FIXED));
    }

    @Test
    @DisplayName("P-07 未知 kind 明确拒绝，消息列出可选值")
    void unknownKindRejected() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> PositionSourceFactory.create("baidu", "AMAP_KEY", null, FIXED));
        assertTrue(e.getMessage().contains("simulate"), e.getMessage());
        assertTrue(e.getMessage().contains("amap"), e.getMessage());
        assertTrue(e.getMessage().contains("custom"), e.getMessage());
    }

    @Test
    @DisplayName("位置记录拒绝越界坐标与非法电量，坐标系统一 WGS84 后越界即数据错")
    void positionFixRejectsInvalid() {
        Instant at = Instant.parse("2026-11-26T10:00:00Z");
        assertThrows(IllegalArgumentException.class, () -> fix("DV1", 181d, 39.9d, at));
        assertThrows(IllegalArgumentException.class, () -> fix("DV1", 116.4d, 91d, at));
        assertThrows(IllegalArgumentException.class, () -> fix(" ", 116.4d, 39.9d, at));
        assertThrows(IllegalArgumentException.class, () -> fix("DV1", 116.4d, 39.9d, null));
        assertThrows(IllegalArgumentException.class,
                () -> new PositionFix("DV1", "CO1", 116.4d, 39.9d, 1d, -1, 50d, at));
        assertThrows(IllegalArgumentException.class,
                () -> new PositionFix("DV1", "CO1", 116.4d, 39.9d, 1d, 8, 120d, at));
    }

    @Test
    @DisplayName("载荷字段与 location-service 场景 POSITION_REPORT 声明逐项对齐")
    void payloadMatchesSceneDeclaration() {
        SceneModel scene = new SceneConfigLoader(engineRoot()).load("default", "location-service");
        SceneModel.EventTypeDef event = scene.eventByKey(PositionReportBridge.EVENT_KEY).orElseThrow();
        assertTrue(event.payloadFields().containsAll(PositionReportBridge.payloadFieldNames()),
                "载荷字段必须被场景声明，缺字段会在落图时静默丢失");
        // 反向：场景声明的字段也必须有来源，否则那条属性永远写不进去
        assertTrue(PositionReportBridge.payloadFieldNames().containsAll(event.payloadFields()),
                "场景声明了载荷里没有的字段：" + event.payloadFields());
        PositionSceneBinding.verify(scene);
        assertTrue(PositionSceneBinding.supports(scene));
    }

    @Test
    @DisplayName("campus 场景未声明位置上报，接线检查返回不支持而不是抛到调用方")
    void campusDoesNotSupportPosition() {
        SceneModel campus = new SceneConfigLoader(engineRoot()).load("default", "campus");
        assertFalse(PositionSceneBinding.supports(campus));
        assertThrows(IllegalStateException.class, () -> PositionSceneBinding.verify(campus));
    }

    @Test
    @DisplayName("上报桥接：首次上报 gap=0，第二次按时间差算，字段类型可直接进执行器")
    void bridgeBuildsPayload() {
        List<Map<String, Object>> sent = new ArrayList<>();
        PositionReportBridge bridge = new PositionReportBridge((key, payload) -> {
            assertEquals("POSITION_REPORT", key);
            sent.add(payload);
        });
        Instant t0 = Instant.parse("2026-11-26T10:00:00Z");
        bridge.report(fix("DV7001", 116.3975d, 39.9087d, t0));
        bridge.report(fix("DV7001", 116.3976d, 39.9088d, t0.plusSeconds(20)));

        assertEquals(2, sent.size());
        assertEquals(0, sent.get(0).get("reportGapSeconds"));
        assertEquals(20, sent.get(1).get("reportGapSeconds"));
        assertEquals("DV7001", sent.get(0).get("deviceId"));
        assertEquals("CO5001", sent.get(0).get("courierId"));
        assertEquals(116.3975d, sent.get(0).get("lng"));
        assertEquals(82d, sent.get(0).get("batteryPct"));
        assertEquals("2026-11-26T10:00:00Z", sent.get(0).get("reportedAt"));
    }

    @Test
    @DisplayName("上报桥接：落点抛异常时只记 WARN，不打断后续记录")
    void bridgeSwallowsSinkFailure() {
        List<Map<String, Object>> sent = new ArrayList<>();
        PositionReportBridge bridge = new PositionReportBridge((key, payload) -> {
            if (sent.isEmpty()) {
                sent.add(payload);
                throw new IllegalStateException("图存储暂时不可用");
            }
            sent.add(payload);
        });
        Instant t0 = Instant.parse("2026-11-26T10:00:00Z");
        bridge.report(fix("DV7001", 116.3975d, 39.9087d, t0));
        bridge.report(fix("DV7002", 116.3877d, 39.9165d, t0.plusSeconds(20)));
        assertEquals(2, sent.size(), "一条失败不能让同批后续记录一起丢");
    }

    @Test
    @DisplayName("取数服务：一批上报全部转载荷，未知状态的源返回空列表不报错")
    void ingestPollsAndReports() {
        SimulatedPositionSource source = SimulatedPositionSource.of(
                new SimulatedPositionSource.Config(20261126L, 2, 20, 1.5, 10, 116.3975, 39.9087), FIXED);
        List<Map<String, Object>> received = new ArrayList<>();
        PositionIngestService service = new PositionIngestService(source,
                new PositionReportBridge((key, payload) -> received.add(payload)));

        assertEquals("simulate", service.sourceKind());
        assertTrue(service.available());
        assertEquals(2, service.pollOnce(10).size());
        assertEquals(2, received.size());
        assertEquals(2, service.pollOnce(10).size(), "第二次拉取应继续推进游标而不是重复第一批");
        assertNotEquals(received.get(0).get("reportedAt"), received.get(2).get("reportedAt"));
    }

    @Test
    @DisplayName("配置解析：mock 别名归一为 simulate，amap 原值保留")
    void settingsParsedFromRuntime(@TempDir Path tmp) throws IOException {
        /* 用临时目录造配置，不读仓库里的 config/engine/runtime.json。
         * 为什么：那个文件是**运行期环境数据**，运维会按实际情况改 kind
         * （比如切到 amap 接真实位置源）。测试若断言它必须是 mock，
         * 一改配置就红——测试与运行期状态耦合，红的原因跟代码对错无关。
         * 这里自建一份内容确定的配置，断言才有意义。 */
        Path engine = tmp.resolve("engine");
        Files.createDirectories(engine.resolve("scenes"));
        Files.writeString(engine.resolve("runtime.json"), """
                {
                  "tenant": "default",
                  "defaultScene": "campus",
                  "positionSource": {
                    "kind": "mock",
                    "amapKeyEnv": "AMAP_KEY",
                    "simulate": { "seed": 20261126, "devices": 5 }
                  }
                }
                """);
        PositionSourceSettings settings = PositionSourceSettings.load(engine);
        assertEquals("simulate", settings.kind());
        assertEquals("AMAP_KEY", settings.amapKeyEnv());
        assertEquals(20261126L, settings.simulate().seed());
        assertEquals("mock", settings.rawKind(), "原值要保留，前端照原值显示才不会凭空变化");
        assertEquals("simulate", settings.createSource().kind());

        // amap 场景：原值与归一值都应是 amap，且缺密钥时构造失败而不是静默降级
        Files.writeString(engine.resolve("runtime.json"), """
                {
                  "tenant": "default",
                  "defaultScene": "campus",
                  "positionSource": { "kind": "amap", "amapKeyEnv": "AMAP_KEY" }
                }
                """);
        PositionSourceSettings amap = PositionSourceSettings.load(engine);
        assertEquals("amap", amap.rawKind());
        assertEquals("amap", amap.kind());

        PositionSourceSettings fallback = PositionSourceSettings.load(Path.of("不存在的目录"));
        assertEquals("simulate", fallback.kind());
        assertEquals(SimulatedPositionSource.DEFAULT_SEED, fallback.simulate().seed());
    }

    @Test
    @DisplayName("端到端：模拟源经桥接与分派器写进 location-service 场景的图，重放不重复写")
    void endToEndWritesPositionIntoGraph() {
        com.campus.graph.dao.InMemoryGraphStore store = new com.campus.graph.dao.InMemoryGraphStore();
        com.campus.graph.engine.GraphSceneTypes sceneTypes = new com.campus.graph.engine.GraphSceneTypes(
                engineRoot().toString(), "location-service");
        sceneTypes.init();
        SceneModel scene = sceneTypes.sceneOrNull();
        store.setCatalog(com.campus.graph.engine.GraphSceneTypes.catalogOf(scene));
        store.upsertNode(scene.entityByLabel("Courier").map(com.campus.graph.domain.SceneTypeRef::of).orElseThrow(),
                "CO5001", Map.of("courierId", "CO5001"));
        store.upsertNode(scene.entityByLabel("Device").map(com.campus.graph.domain.SceneTypeRef::of).orElseThrow(),
                "DV7001", Map.of("deviceId", "DV7001"));

        ExecutorPositionDispatcher dispatcher = new ExecutorPositionDispatcher(sceneTypes, store);
        assertTrue(dispatcher.bound(), "location-service 场景应接得上位置上报");
        assertEquals("location-service", dispatcher.boundSceneId());

        PositionReportBridge bridge = new PositionReportBridge(dispatcher);
        Instant t0 = Instant.parse("2026-11-26T10:00:00Z");
        bridge.report(fix("DV7001", 116.3975d, 39.9087d, t0));
        bridge.report(fix("DV7001", 116.3976d, 39.9088d, t0.plusSeconds(20)));

        Map<String, Object> courier = store.nodeProps(
                scene.entityByLabel("Courier").map(com.campus.graph.domain.SceneTypeRef::of).orElseThrow(),
                "CO5001");
        // 图存储里的属性统一是 JsonNode，比较前先取值，避免断言写法被存储实现绑死
        assertEquals(116.3976d, num(courier.get("lng")), "第二次上报应覆盖经纬度");
        assertEquals(39.9088d, num(courier.get("lat")));
        assertEquals(20d, num(courier.get("reportGapSeconds")));
        assertTrue(String.valueOf(courier.get("lastFixAt")).contains("2026-11-26"));

        Map<String, Object> device = store.nodeProps(
                scene.entityByLabel("Device").map(com.campus.graph.domain.SceneTypeRef::of).orElseThrow(),
                "DV7001");
        assertEquals(82d, num(device.get("batteryPct")));

        // 同一时间戳与设备的重投是重复事件，不应再改图
        bridge.report(fix("DV7001", 1d, 1d, t0.plusSeconds(20)));
        Map<String, Object> after = store.nodeProps(
                scene.entityByLabel("Courier").map(com.campus.graph.domain.SceneTypeRef::of).orElseThrow(),
                "CO5001");
        assertEquals(116.3976d, num(after.get("lng")), "幂等键命中时不应写入重复位置");
    }

    private static double num(Object value) {
        if (value instanceof com.fasterxml.jackson.databind.JsonNode node) {
            return node.asDouble();
        }
        return ((Number) value).doubleValue();
    }

    private static List<String> tracks(SimulatedPositionSource source) {
        List<String> out = new ArrayList<>();
        for (PositionFix fix : source.poll(3)) {
            out.add(fix.deviceId() + "@" + fix.lng() + "," + fix.lat());
        }
        return out;
    }
}
