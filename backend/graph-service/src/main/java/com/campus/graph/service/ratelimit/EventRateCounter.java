package com.campus.graph.service.ratelimit;

/**
 * 事件速率计数器：回答「本窗口内这个 key 已经用了多少次」。
 *
 * <p>抽成接口的原因是多实例语义：进程内 Map 计数在多实例部署时各算各的，
 * 实际放行速率会变成上限乘以实例数。要精确就得把计数放到实例之外的共享存储里。
 * 计数放在哪是部署形态决定的，配额判定本身不该跟着改。
 *
 * <p>窗口是定长窗口（不是滑动窗口）：实现只需要按「窗口序号」分 key，
 * 过期交给存储（本地由 Map 覆盖，Redis 由 EXPIRE），调用方不必自己判断翻页。
 */
public interface EventRateCounter {

    /**
     * 记一次事件并返回本窗口内的累计次数（含本次，从 1 开始）。
     *
     * @param key           计数键，通常形如 {@code tenant:<tenantId>}
     * @param windowSeconds 窗口长度（秒），Redis 实现用它设过期
     * @return 本窗口内的累计次数
     */
    long incrementAndGet(String key, long windowSeconds);

    /**
     * 计数语义标识，随 42901 的 data.mode 返回。
     *
     * <p>取值必须如实：{@code local} 是单实例语义，{@code redis} 才是多实例合计精确。
     * 把 local 报成 redis 会让人按「合计不超上限」去压测，然后对不上账。
     */
    String mode();

    /** 清空计数。测试用，生产不需要。 */
    void reset();
}
