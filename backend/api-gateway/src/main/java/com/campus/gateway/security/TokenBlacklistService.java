package com.campus.gateway.security;

import com.campus.common.constant.RedisKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Token 黑名单校验（ADR-15）。Redis 不可用时 <b>默认拒绝</b>（安全优先，需求模型 X-13）。
 */
@Service
public class TokenBlacklistService {

    private static final Logger log = LoggerFactory.getLogger(TokenBlacklistService.class);

    private final ReactiveStringRedisTemplate redisTemplate;

    /**
     * Redis 不可用时的策略：{@code reject}（默认，安全优先，需求模型 X-13）/ {@code allow}（仅本地自检）。
     *
     * <p>本地没有 Redis 容器时，fail-closed 会让所有带 token 的请求全部 401/20003，
     * 联调无法进行；只有显式把该值设为 allow 才放行，且每次请求打 ERROR 日志留痕。
     * 生产 profile 不设置该项，保持 reject。
     */
    @org.springframework.beans.factory.annotation.Value("${campus.gateway.security.redis-unavailable-policy:reject}")
    private String redisUnavailablePolicy;

    public TokenBlacklistService(ReactiveStringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * @return {@code true} 表示已失效（登出/强制下线/账号禁用）
     */
    public Mono<Boolean> isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return Mono.just(true);
        }
        return redisTemplate.hasKey(RedisKeys.tokenBlacklist(jti))
                .defaultIfEmpty(false)
                .onErrorResume(e -> {
                    boolean allow = "allow".equalsIgnoreCase(redisUnavailablePolicy);
                    log.error("Redis 黑名单校验失败，策略={}（reject=安全优先 / allow=仅本地自检）: {}",
                            redisUnavailablePolicy, e.getMessage());
                    return Mono.just(!allow);
                });
    }
}