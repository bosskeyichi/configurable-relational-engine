package com.campus.graph.position;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 模拟位置源：按固定种子生成可复现的轨迹。
 *
 * <p>为什么必须可复现：演示要截图、测试要断言。用 {@link Random} 而不是
 * {@code Math.random()}，同一个种子下第 N 次 poll 的坐标必须完全一致。
 *
 * <p>轨迹形状：每个设备围绕自己的中心点做小幅随机游走，步长由 driftMps 决定。
 * 不模拟真实路网，因为这一层的用途是驱动上报链路与告警规则，不是回放真实路径。
 *
 * <p>时钟可注入：测试要固定时间，生产走系统时钟，两者不能共用一条路径。
 */
public class SimulatedPositionSource implements PositionSource {

    public static final String KIND = "simulate";
    /** 默认种子。换它会换掉整串坐标，演示与测试都依赖这个值不变。 */
    public static final long DEFAULT_SEED = 20261126L;

    private static final double LNG_PER_METER = 1.0 / 111_320.0 / 0.766;
    private static final double LAT_PER_METER = 1.0 / 110_540.0;

    private final long seed;
    private final int deviceCount;
    private final int reportIntervalSeconds;
    private final double driftMps;
    private final int accuracyM;
    private final double startLng;
    private final double startLat;
    private final Clock clock;

    private final Map<String, DeviceState> devices = new LinkedHashMap<>();
    private long tick;

    public SimulatedPositionSource() {
        this(DEFAULT_SEED, 5, 20, 1.5, 10, 116.3975, 39.9087, Clock.systemUTC());
    }

    public SimulatedPositionSource(long seed, int deviceCount, int reportIntervalSeconds, double driftMps,
                                   int accuracyM, double startLng, double startLat, Clock clock) {
        if (deviceCount <= 0) {
            throw new IllegalArgumentException("设备数必须为正：" + deviceCount);
        }
        if (reportIntervalSeconds <= 0) {
            throw new IllegalArgumentException("上报间隔必须为正：" + reportIntervalSeconds);
        }
        if (driftMps < 0) {
            throw new IllegalArgumentException("漂移幅度不能为负：" + driftMps);
        }
        this.seed = seed;
        this.deviceCount = deviceCount;
        this.reportIntervalSeconds = reportIntervalSeconds;
        this.driftMps = driftMps;
        this.accuracyM = accuracyM;
        this.startLng = startLng;
        this.startLat = startLat;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public boolean available() {
        return true;
    }

    /**
     * 拉取增量。第 n 次调用产出第 n 批，批次内容只由 seed 与调用次序决定，
     * 与当前时间无关——否则同一份种子换个时间跑就断言不了。
     */
    @Override
    public synchronized List<PositionFix> poll(int batchSize) {
        if (batchSize <= 0) {
            return List.of();
        }
        int size = Math.min(batchSize, deviceCount);
        List<PositionFix> out = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            out.add(nextFix("DV" + (7001 + i), "CO" + (5001 + i)));
        }
        tick++;
        return out;
    }

    private PositionFix nextFix(String deviceId, String courierId) {
        DeviceState state = devices.computeIfAbsent(deviceId, id -> {
            // 初始位置按序号散开，避免所有设备叠在同一个点上看不出轨迹
            int index = devices.size();
            Random init = new Random(seed + index * 977L);
            double offsetLng = (init.nextDouble() - 0.5) * 0.02;
            double offsetLat = (init.nextDouble() - 0.5) * 0.02;
            return new DeviceState(startLng + offsetLng, startLat + offsetLat,
                    60d + init.nextDouble() * 35d, init.nextDouble() * 30d);
        });

        // 每个设备一条独立的随机序列：共用一条 Random 会让新增设备改变其它设备的轨迹
        Random random = new Random(seed + deviceId.hashCode() * 31L + tick * 7919L);
        double stepMeters = driftMps * reportIntervalSeconds * random.nextDouble();
        double heading = random.nextDouble() * Math.PI * 2;
        state.lng += Math.cos(heading) * stepMeters * LNG_PER_METER;
        state.lat += Math.sin(heading) * stepMeters * LAT_PER_METER;
        state.batteryPct = Math.max(0d, state.batteryPct - random.nextDouble() * 0.2);

        Instant reportedAt = clock.instant().plusSeconds(reportIntervalSeconds * tick);
        return new PositionFix(deviceId, courierId, round(state.lng), round(state.lat),
                round(driftMps * random.nextDouble()), accuracyM, round(state.batteryPct), reportedAt);
    }

    private static double round(double value) {
        return Math.round(value * 1_000_000d) / 1_000_000d;
    }

    private static final class DeviceState {
        private double lng;
        private double lat;
        private double batteryPct;
        private final double onlineMinutes;

        private DeviceState(double lng, double lat, double batteryPct, double onlineMinutes) {
            this.lng = lng;
            this.lat = lat;
            this.batteryPct = batteryPct;
            this.onlineMinutes = onlineMinutes;
        }
    }

    /** 配置视图，供装配处从 runtime.json 构造。 */
    public record Config(long seed, int deviceCount, int reportIntervalSeconds, double driftMps,
                         int accuracyM, double startLng, double startLat) {
        public static Config defaults() {
            return new Config(DEFAULT_SEED, 5, 20, 1.5, 10, 116.3975, 39.9087);
        }
    }

    public static SimulatedPositionSource of(Config config, Clock clock) {
        Config c = config == null ? Config.defaults() : config;
        return new SimulatedPositionSource(c.seed(), c.deviceCount(), c.reportIntervalSeconds(),
                c.driftMps(), c.accuracyM(), c.startLng(), c.startLat(), clock);
    }
}
