package com.campus.auth.security;

import com.campus.common.constant.RedisKeys;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Set;

/**
 * 令牌登记、黑名单与刷新令牌一次性轮换（ADR-15 / 契约 §1.3~§1.4）。
 */
@Component
public class TokenStore {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TokenStore.class);

    /**
     * Redis 故障时的本地防重放兜底：refresh jti → 过期时间戳（毫秒）。
     * 只在 Redis 不可用期间生效，容量上限 {@value #LOCAL_REPLAY_CAPACITY}，避免无界增长。
     */
    private static final int LOCAL_REPLAY_CAPACITY = 5000;
    private final java.util.Map<String, Long> localConsumedRefresh =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(1024, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Long> eldest) {
                    return size() > LOCAL_REPLAY_CAPACITY;
                }
            });

    private final StringRedisTemplate redisTemplate;

    public TokenStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 登记访问令牌 jti（TTL=剩余有效期）。
     *
     * <p>Redis 不可用时只告警、不阻断登录（令牌本身由 JWT 签名保证有效性；
     * 代价是登出/强制下线在该窗口内失效，已记入 README RISK-REDIS-01）。
     */
    public void registerAccess(String jti, long userId, long ttlSeconds) {
        try {
            Duration ttl = Duration.ofSeconds(Math.max(1, ttlSeconds));
            redisTemplate.opsForValue().set(RedisKeys.token(jti), String.valueOf(userId), ttl);
            redisTemplate.opsForSet().add(RedisKeys.userSessions(userId), jti);
            redisTemplate.expire(RedisKeys.userSessions(userId), ttl);
        } catch (RuntimeException e) {
            log.error("Redis 不可用，令牌登记失败（登出/强制下线在该窗口内失效） jti={} err={}", jti, e.getMessage());
        }
    }

    /** 登记刷新令牌 jti（用于一次性轮换判定）；Redis 不可用时告警放行。 */
    public void registerRefresh(String jti, long userId, long ttlSeconds) {
        try {
            redisTemplate.opsForValue().set(refreshKey(jti), String.valueOf(userId),
                    Duration.ofSeconds(Math.max(1, ttlSeconds)));
        } catch (RuntimeException e) {
            log.error("Redis 不可用，刷新令牌登记失败 jti={} err={}", jti, e.getMessage());
        }
    }

    /**
     * 消费刷新令牌：返回 true 表示首次使用（已删除），false 表示不存在/已用过。
     *
     * <p>Redis 不可用时改用本地有界缓存做一次性判定（仍是防重放语义，只是范围限于本实例），
     * 而不是直接放行。
     */
    public boolean consumeRefresh(String jti) {
        try {
            Boolean removed = redisTemplate.delete(refreshKey(jti));
            return Boolean.TRUE.equals(removed);
        } catch (RuntimeException e) {
            log.error("Redis 不可用，刷新令牌一次性判定降级为本地防重放 jti={} err={}", jti, e.getMessage());
            long now = System.currentTimeMillis();
            localConsumedRefresh.values().removeIf(exp -> exp < now);
            Long previous = localConsumedRefresh.putIfAbsent(jti, now + 7 * 24 * 3600_000L);
            return previous == null;
        }
    }

    /** 拉黑单个访问令牌；Redis 异常时抛出（登出必须成功，否则安全语义丢失）。 */
    public void blacklist(String jti, long ttlSeconds) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(RedisKeys.tokenBlacklist(jti), "1",
                    Duration.ofSeconds(Math.max(1, ttlSeconds)));
            redisTemplate.delete(RedisKeys.token(jti));
        } catch (RuntimeException e) {
            log.error("Redis 不可用，令牌拉黑失败 jti={} err={}", jti, e.getMessage());
            throw new com.campus.common.exception.BizException(
                    com.campus.common.api.ErrorCode.DOWNSTREAM_UNAVAILABLE, "登出失败：缓存服务不可用");
        }
    }

    /** 黑名单查询：Redis 异常时按"已失效"处理（fail-closed）。 */
    public boolean isBlacklisted(String jti) {
        if (jti == null || jti.isBlank()) {
            return true;
        }
        try {
            Boolean has = redisTemplate.hasKey(RedisKeys.tokenBlacklist(jti));
            return Boolean.TRUE.equals(has);
        } catch (RuntimeException e) {
            log.error("Redis 不可用，黑名单查询 fail-closed jti={} err={}", jti, e.getMessage());
            return true;
        }
    }

    /** 强制下线：把该用户所有已登记 jti 拉黑并清空会话集合。 */
    public int kickAll(long userId, long ttlSeconds) {
        Set<String> jtis;
        try {
            jtis = redisTemplate.opsForSet().members(RedisKeys.userSessions(userId));
        } catch (RuntimeException e) {
            // Redis 不可用：本实例无会话登记信息，降级为"无会话可踢"并告警（不影响 refresh 重放判定）
            log.error("Redis 不可用，强制下线降级为无操作 userId={} err={}", userId, e.getMessage());
            return 0;
        }
        int count = 0;
        if (jtis != null) {
            for (String jti : jtis) {
                blacklist(jti, ttlSeconds);
                count++;
            }
        }
        try {
            redisTemplate.delete(RedisKeys.userSessions(userId));
        } catch (RuntimeException ignored) {
            // 会话集合清理失败不改变已拉黑结果
        }
        return count;
    }

    private static String refreshKey(String jti) {
        return "auth:refresh:" + jti;
    }
}