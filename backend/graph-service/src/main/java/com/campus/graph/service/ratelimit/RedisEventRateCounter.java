package com.campus.graph.service.ratelimit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/**
 * Redis 共享计数：多实例合计不超过上限（§104 E3-4）。
 *
 * <p>为什么要带窗口序号的分 key：定长窗口靠 key 换名来「翻页」，过期交给 Redis。
 * 若把所有计数写进同一个 key 再自己判断翻页，多实例之间的翻页时机会不一致，
 * 边界那一秒的通过量会成倍放大——那是把单实例的问题搬到分布式后更难查。
 *
 * <p>为什么不要求 INCR 与 EXPIRE 原子：Lua 也能做，但这里选了「先 INCR，TTL 缺失就补 EXPIRE」。
 * 后果只可能是某个窗口的 key 少一次过期设置，而每次 INCR 后都会复查 TTL 并补设，
 * 下一批请求就会修回来；即使进程在 INCR 与 EXPIRE 之间崩掉，最多留下一个无 TTL 的 key，
 * 由运维清理或由后续同名窗口覆盖——不会导致放行量超过上限。用 Lua 换这点收益没有必要。
 */
public class RedisEventRateCounter implements EventRateCounter {

    private static final Logger log = LoggerFactory.getLogger(RedisEventRateCounter.class);

    /** key 前缀：与其他业务 key 分开，便于运维按前缀统计与清理。 */
    private static final String PREFIX = "graph:ratelimit:events";

    private final StringRedisTemplate redis;

    public RedisEventRateCounter(StringRedisTemplate redis) {
        if (redis == null) {
            throw new IllegalArgumentException("RedisEventRateCounter 需要 StringRedisTemplate");
        }
        this.redis = redis;
    }

    @Override
    public long incrementAndGet(String key, long windowSeconds) {
        if (windowSeconds <= 0) {
            throw new IllegalArgumentException("窗口长度必须为正数，当前 " + windowSeconds);
        }
        long now = System.currentTimeMillis();
        long seq = now / (windowSeconds * 1000L);
        String fullKey = PREFIX + ":" + seq + ":" + key;
        Long used = redis.opsForValue().increment(fullKey);
        long value = used == null ? 0L : used;
        // 每个窗口的第一个请求负责设过期；多实例同时进来时都可能是「第一个」，
        // 重复设过期是幂等的，不影响计数。
        if (value <= 1L || ttlMissing(fullKey)) {
            redis.expire(fullKey, Duration.ofSeconds(windowSeconds + 1));
        }
        return value;
    }

    /** TTL 缺失（-1 无过期、-2 不存在）时补设；查询失败按「需要补设」处理，宁可多设一次。 */
    private boolean ttlMissing(String fullKey) {
        try {
            Long ttl = redis.getExpire(fullKey);
            return ttl == null || ttl < 0;
        } catch (RuntimeException e) {
            log.warn("查询速率 key 过期时间失败，按需补设处理 key={}：{}", fullKey, e.getMessage());
            return true;
        }
    }

    @Override
    public String mode() {
        return "redis";
    }

    @Override
    public void reset() {
        // 只清本前缀下的 key：共享 Redis 里可能还有别的服务的数据，不能 FLUSHDB
        try {
            java.util.Set<String> keys = redis.keys(PREFIX + ":*");
            if (keys != null && !keys.isEmpty()) {
                redis.delete(keys);
            }
        } catch (RuntimeException e) {
            log.warn("清理速率 key 失败：{}", e.getMessage());
        }
    }
}
