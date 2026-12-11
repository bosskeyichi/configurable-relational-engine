package com.campus.graph.position;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 位置源配置视图，只解析 runtime.json 的 positionSource 段。
 *
 * <p>为什么不塞进 SceneConfigLoader.RuntimeConfig：那个 record 同时承载租户、
 * 默认场景与隐私参数，多方并行改动时改一行就要整块重排。位置源的参数只有它自己用，
 * 单独解析一次（启动期一次 IO）换来的解耦是值得的。别名归一也在这一层做，
 * 与 {@link PositionSourceFactory#normalizeKind} 共用同一份规则。
 *
 * <p>缺文件或缺字段一律回落默认值：位置源是可选能力，没配就不该阻止服务启动。
 * 只有"明确选了 amap/custom 却没有对应条件"才失败，且失败发生在装配时而不是解析时。
 */
public final class PositionSourceSettings {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 配置里写的原名，如旧名 mock；接口与状态页要回显它，归一值另存 */
    private final String rawKind;
    private final String kind;
    private final String amapKeyEnv;
    private final SimulatedPositionSource.Config simulate;

    public PositionSourceSettings(String kind, String amapKeyEnv, SimulatedPositionSource.Config simulate) {
        this.rawKind = kind == null || kind.isBlank() ? SimulatedPositionSource.KIND : kind.trim();
        this.kind = PositionSourceFactory.normalizeKind(kind);
        this.amapKeyEnv = amapKeyEnv == null || amapKeyEnv.isBlank() ? "AMAP_KEY" : amapKeyEnv;
        this.simulate = simulate == null ? SimulatedPositionSource.Config.defaults() : simulate;
    }

    public static PositionSourceSettings defaults() {
        return new PositionSourceSettings(SimulatedPositionSource.KIND, "AMAP_KEY",
                SimulatedPositionSource.Config.defaults());
    }

    /** 从引擎配置根目录读 runtime.json 的 positionSource 段。文件不存在时用默认值。 */
    public static PositionSourceSettings load(Path engineRoot) {
        if (engineRoot == null) {
            return defaults();
        }
        Path file = engineRoot.resolve("runtime.json");
        if (!Files.isRegularFile(file)) {
            return defaults();
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(Files.readString(file));
        } catch (IOException e) {
            throw new IllegalStateException("解析运行时配置失败：" + e.getMessage(), e);
        }
        JsonNode source = root.path("positionSource");
        if (!source.isObject()) {
            return defaults();
        }
        String kind = source.path("kind").asText(SimulatedPositionSource.KIND);
        String keyEnv = source.path("amapKeyEnv").asText("AMAP_KEY");
        return new PositionSourceSettings(kind, keyEnv, parseSimulate(source.path("simulate")));
    }

    private static SimulatedPositionSource.Config parseSimulate(JsonNode node) {
        SimulatedPositionSource.Config d = SimulatedPositionSource.Config.defaults();
        if (!node.isObject()) {
            return d;
        }
        return new SimulatedPositionSource.Config(
                node.path("seed").asLong(d.seed()),
                node.path("devices").asInt(d.deviceCount()),
                node.path("reportIntervalSeconds").asInt(d.reportIntervalSeconds()),
                node.path("driftMps").asDouble(d.driftMps()),
                node.path("accuracyM").asInt(d.accuracyM()),
                node.path("startLng").asDouble(d.startLng()),
                node.path("startLat").asDouble(d.startLat()));
    }

    /** 归一后的类型标识，装配与日志用它 */
    public String kind() {
        return kind;
    }

    /** 配置里的原始写法。旧名 mock 会原样返回，前端据此不会看到值凭空变化 */
    public String rawKind() {
        return rawKind;
    }

    public String amapKeyEnv() {
        return amapKeyEnv;
    }

    public SimulatedPositionSource.Config simulate() {
        return simulate;
    }

    /** 每次调用都新建实例：位置源持有游标状态，跨请求共用一个实例会把轨迹接错。 */
    public PositionSource createSource() {
        return PositionSourceFactory.create(kind, amapKeyEnv, simulate, java.time.Clock.systemUTC());
    }
}
