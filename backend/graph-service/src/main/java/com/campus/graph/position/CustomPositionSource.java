package com.campus.graph.position;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.ServiceLoader;

/**
 * 客户自有定位网关。本次只留 SPI 加载骨架。
 *
 * <p>为什么用 ServiceLoader 而不是反射类名：类名写进配置等于让配置文件决定加载哪段代码，
 * 一旦配置被改就是任意代码执行；SPI 把可加载范围限定在打包时登记的实现里。
 *
 * <p>找不到实现时明确失败：接了客户网关却没实现适配器，跑起来只会静默无数据，
 * 这种问题在联调阶段很难定位。
 */
public class CustomPositionSource implements PositionSource {

    public static final String KIND = "custom";

    private static final Logger log = LoggerFactory.getLogger(CustomPositionSource.class);

    private final PositionSource delegate;

    public CustomPositionSource(PositionSource delegate) {
        if (delegate == null) {
            throw new IllegalStateException("位置源 kind=custom 未找到实现："
                    + "请在 META-INF/services/" + PositionSource.class.getName() + " 中登记自定义实现");
        }
        this.delegate = delegate;
        log.info("自定义位置源已装配：{}", delegate.getClass().getName());
    }

    /**
     * 按 SPI 查找实现；找不到直接失败，不退回模拟源。
     *
     * <p>跳过本类自身：本类也实现了 PositionSource，若它被登记进 SPI 会形成自引用。
     */
    public static CustomPositionSource load() {
        for (PositionSource candidate : ServiceLoader.load(PositionSource.class)) {
            if (candidate instanceof CustomPositionSource) {
                continue;
            }
            return new CustomPositionSource(candidate);
        }
        return new CustomPositionSource(null);
    }

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public List<PositionFix> poll(int batchSize) {
        return delegate.poll(batchSize);
    }

    @Override
    public void subscribe(java.util.function.Consumer<PositionFix> handler) {
        delegate.subscribe(handler);
    }

    @Override
    public boolean available() {
        return delegate.available();
    }
}
