package com.campus.graph.position;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;

/**
 * 按运行时配置装配位置源。
 *
 * <p>{@code kind} 的取值历史上有两套：P2/P3 写的是 mock，接口文档改成 simulate。
 * 这里把 mock 当别名归一到 simulate 并记 WARN，而不是直接拒绝——runtime.json 的
 * 取值已经通过 {@code /api/graph/scene/list} 暴露给前端，硬改会让前端显示旧值。
 *
 * <p>装配失败一律抛异常，不做静默降级：位置源是外部依赖，选错类型却跑起来，
 * 最终表现是一堆空轨迹，排查成本远高于启动就报错。
 */
public final class PositionSourceFactory {

    private static final Logger log = LoggerFactory.getLogger(PositionSourceFactory.class);

    /** 历史别名，内部统一归一到 simulate */
    public static final String LEGACY_MOCK = "mock";

    private PositionSourceFactory() {
    }

    /**
     * 归一 kind：去掉首尾空白并转小写，mock 映射为 simulate。
     *
     * @return 归一后的 kind；空白输入按 simulate 处理，与 runtime.json 缺省值一致
     */
    public static String normalizeKind(String kind) {
        if (kind == null || kind.isBlank()) {
            return SimulatedPositionSource.KIND;
        }
        String trimmed = kind.trim().toLowerCase(java.util.Locale.ROOT);
        if (LEGACY_MOCK.equals(trimmed)) {
            log.warn("位置源 kind=mock 是旧名，已按 simulate 处理；请把 runtime.json 的 positionSource.kind 改为 simulate");
            return SimulatedPositionSource.KIND;
        }
        return trimmed;
    }

    /**
     * 装配位置源。
     *
     * @param kind         runtime.json 的 positionSource.kind，允许旧名 mock
     * @param amapKeyEnv   高德密钥的环境变量名，只传名不传值
     * @param simulate     模拟源参数，可为 null 走默认
     * @param clock        时钟，测试固定时间用
     */
    public static PositionSource create(String kind, String amapKeyEnv,
                                        SimulatedPositionSource.Config simulate, Clock clock) {
        String normalized = normalizeKind(kind);
        return switch (normalized) {
            case SimulatedPositionSource.KIND -> SimulatedPositionSource.of(simulate, clock);
            case AmapPositionSource.KIND -> new AmapPositionSource(amapKeyEnv);
            case CustomPositionSource.KIND -> CustomPositionSource.load();
            default -> throw new IllegalStateException("未知位置源 kind=" + kind
                    + "，可选 simulate / amap / custom");
        };
    }

    /** 固定返回模拟源。启动失败时不应该发生，仅供需要"一定有源"的场景使用。 */
    public static PositionSource simulateOnly() {
        return SimulatedPositionSource.of(null, Clock.systemUTC());
    }
}
