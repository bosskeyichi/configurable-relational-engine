package com.campus.auth.security;

import com.campus.common.constant.RedisKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 登录失败计数与账号锁定（ADR-15：连续失败 5 次锁定 15 分钟，Redis 计数）。
 *
 * <p><b>Redis 不可用时的降级策略（已记入 services/README.md RISK-REDIS-01）</b>：
 * 锁定计数 <b>fail-open</b>（返回未锁定并告警），保证认证链路不因缓存故障整体瘫痪；
 * 令牌黑名单校验则 <b>fail-closed</b>（网关侧默认拒绝），安全优先。
 */
@Component
public class LoginAttemptGuard {

    public static final int MAX_FAILURES = 5;
    public static final Duration LOCK_DURATION = Duration.ofMinutes(15);

    private static final Logger log = LoggerFactory.getLogger(LoginAttemptGuard.class);

    private final StringRedisTemplate redisTemplate;

    public LoginAttemptGuard(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /** 当前是否已锁定；Redis 异常时降级为未锁定。 */
    public boolean isLocked(String account) {
        try {
            String raw = redisTemplate.opsForValue().get(RedisKeys.loginFail(account));
            return raw != null && parse(raw) >= MAX_FAILURES;
        } catch (RuntimeException e) {
            log.error("Redis 失败计数不可用，锁定检查降级为放行 account={} err={}", account, e.getMessage());
            return false;
        }
    }

    /** 剩余锁定秒数（用于 20004 提示），未锁定或 Redis 不可用返回 0。 */
    public long remainingLockSeconds(String account) {
        try {
            Long ttl = redisTemplate.getExpire(RedisKeys.loginFail(account));
            return ttl == null || ttl < 0 ? 0 : ttl;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** 记录一次失败，返回累计次数；Redis 异常时返回 1（不阻断登录流程）。 */
    public long recordFailure(String account) {
        try {
            String key = RedisKeys.loginFail(account);
            Long count = redisTemplate.opsForValue().increment(key);
            if (count != null && count == 1L) {
                redisTemplate.expire(key, LOCK_DURATION);
            }
            Long ttl = redisTemplate.getExpire(key);
            if (ttl == null || ttl < 0) {
                redisTemplate.expire(key, LOCK_DURATION);
            }
            return count == null ? 1L : count;
        } catch (RuntimeException e) {
            log.error("Redis 失败计数不可用，本次失败未计入 account={} err={}", account, e.getMessage());
            return 1L;
        }
    }

    /** 登录成功清除计数；Redis 异常只告警。 */
    public void clear(String account) {
        try {
            redisTemplate.delete(RedisKeys.loginFail(account));
        } catch (RuntimeException e) {
            log.warn("清除失败计数失败 account={} err={}", account, e.getMessage());
        }
    }

    private static long parse(String raw) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
