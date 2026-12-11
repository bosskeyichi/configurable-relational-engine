package com.campus.graph.service.ratelimit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 进程内定长窗口计数（默认实现）。
 *
 * <p>单实例内精确；多实例部署时每个实例各算各的，实际放行速率是上限乘以实例数。
 * 这个限制写在 {@link #mode()} 的返回值里，随 42901 一起吐给调用方，
 * 不让人靠猜。
 */
public class LocalEventRateCounter implements EventRateCounter {

    /** 计数键 -> 当前窗口。key 集合随租户数增长，租户是部署维度，量级可控。 */
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    @Override
    public long incrementAndGet(String key, long windowSeconds) {
        if (windowSeconds <= 0) {
            throw new IllegalArgumentException("窗口长度必须为正数，当前 " + windowSeconds);
        }
        long seq = System.currentTimeMillis() / (windowSeconds * 1000L);
        Window window = windows.compute(key, (k, existing) -> {
            if (existing == null || existing.seq != seq) {
                return new Window(seq);
            }
            return existing;
        });
        return window.count.incrementAndGet();
    }

    @Override
    public String mode() {
        return "local";
    }

    @Override
    public void reset() {
        windows.clear();
    }

    /** 一个窗口的计数。seq 变化即整窗重置，等价于定长窗口翻页。 */
    private static final class Window {
        private final long seq;
        private final AtomicLong count = new AtomicLong();

        private Window(long seq) {
            this.seq = seq;
        }
    }
}
