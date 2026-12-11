package com.campus.graph.config;

import com.campus.graph.service.ratelimit.EventRateCounter;
import com.campus.graph.service.ratelimit.LocalEventRateCounter;
import com.campus.graph.service.ratelimit.RedisEventRateCounter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 事件速率计数的装配（§104 E3-4）。
 *
 * <p>为什么用配置开关而不是「有 Redis 就用 Redis」：可用性探测发生在运行期，
 * 而限流语义必须在启动时就确定。偷偷切换会让同一份配置在不同时刻给出不同的放行语义，
 * 压测结果无法复现。宁可启动时明确失败，也不运行期静默降级。
 *
 * <p>开关取值：
 * <ul>
 *   <li>{@code local}（默认）——进程内定长窗口，单实例内精确；</li>
 *   <li>{@code redis}——Redis 共享计数，多实例合计不超过上限。</li>
 * </ul>
 * 选 {@code redis} 但容器里没有 {@link StringRedisTemplate} 时直接抛异常终止启动：
 * 配置要求精确限流却拿不到共享存储，静默退回 local 等于让「精确」这个承诺作废。
 */
@Configuration
public class RateLimitConfiguration {

    private static final Logger log = LoggerFactory.getLogger(RateLimitConfiguration.class);

    @Bean
    public EventRateCounter eventRateCounter(TenantProperties props,
                                             ObjectProvider<StringRedisTemplate> redisProvider) {
        String mode = props.getRateLimitMode();
        if ("redis".equalsIgnoreCase(mode)) {
            StringRedisTemplate redis = redisProvider.getIfAvailable();
            if (redis == null) {
                throw new IllegalStateException(
                        "graph.tenant.rate-limit-mode=redis 但容器中没有 StringRedisTemplate；"
                                + "检查 spring.data.redis.host/port/password 是否配齐");
            }
            log.info("事件速率使用 Redis 共享计数（多实例合计精确）");
            return new RedisEventRateCounter(redis);
        }
        if (!"local".equalsIgnoreCase(mode)) {
            // 拼错开关值不能静默当成 local：那会让人以为开的是 redis
            throw new IllegalStateException(
                    "graph.tenant.rate-limit-mode 只能是 local 或 redis，当前值：" + mode);
        }
        log.info("事件速率使用进程内窗口（单实例精确；多实例放行量=上限×实例数）");
        return new LocalEventRateCounter();
    }
}
