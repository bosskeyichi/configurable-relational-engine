package com.campus.realtime.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis 配置：统一使用 String 序列化，排行榜走 ZSET（{@code rank:course} / {@code rank:club}），
 * 预警去重走 SETNX（{@code warning:dedup:{studentId}:{date}:{rule}}，TTL 25h）——
 * 键名与 docs/数据库设计.md §13 严格一致。
 */
@Configuration
public class RedisConfig {

    @Bean
    public StringRedisTemplate stringRedisTemplate(RedisConnectionFactory factory) {
        return new StringRedisTemplate(factory);
    }

    @Bean
    public ObjectMapper objectMapper() {
        return new ObjectMapper();
    }
}
