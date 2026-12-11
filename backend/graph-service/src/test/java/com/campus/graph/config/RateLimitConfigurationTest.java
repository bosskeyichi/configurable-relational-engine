package com.campus.graph.config;

import com.campus.graph.service.ratelimit.EventRateCounter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 速率计数的装配开关（§104 E3-4）。
 *
 * <p>这组用例盯的是「配置说的是什么，拿到的就必须是什么」：
 * 开关拼错、要求 redis 却没有模板，都必须当场失败。
 * 静默退回 local 是这里最坏的失败方式——它让「精确限流」这个承诺在无人察觉时作废，
 * 而压测的人还会以为自己在测合计口径。
 */
class RateLimitConfigurationTest {

    private final RateLimitConfiguration config = new RateLimitConfiguration();

    @SuppressWarnings("unchecked")
    private ObjectProvider<StringRedisTemplate> provider(StringRedisTemplate value) {
        ObjectProvider<StringRedisTemplate> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    @Test
    @DisplayName("C-01 默认走本地窗口，mode 如实报 local")
    void defaultsToLocal() {
        TenantProperties props = new TenantProperties();
        EventRateCounter counter = config.eventRateCounter(props, provider(null));
        assertEquals("local", counter.mode());
    }

    @Test
    @DisplayName("C-02 开关为 redis 且模板存在时走共享计数")
    void redisWhenConfigured() {
        TenantProperties props = new TenantProperties();
        props.setRateLimitMode("redis");
        EventRateCounter counter = config.eventRateCounter(props, provider(mock(StringRedisTemplate.class)));
        assertEquals("redis", counter.mode());
    }

    @Test
    @DisplayName("C-03 要求 redis 但没有模板时启动即失败，不静默退回 local")
    void redisWithoutTemplateFailsFast() {
        TenantProperties props = new TenantProperties();
        props.setRateLimitMode("redis");
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> config.eventRateCounter(props, provider(null)));
        assertTrue(e.getMessage().contains("rate-limit-mode"), "消息要指到具体配置项：" + e.getMessage());
    }

    @Test
    @DisplayName("C-04 开关拼错时失败，不能当成 local 蒙混过去")
    void unknownModeFailsFast() {
        TenantProperties props = new TenantProperties();
        props.setRateLimitMode("redis-cluster");
        assertThrows(IllegalStateException.class, () -> config.eventRateCounter(props, provider(null)));
    }

    @Test
    @DisplayName("C-05 空白开关收敛成 local：未配环境变量时不能因为空串启动失败")
    void blankModeFallsBackToLocal() {
        TenantProperties props = new TenantProperties();
        props.setRateLimitMode("   ");
        assertEquals("local", props.getRateLimitMode());
        assertEquals("local", config.eventRateCounter(props, provider(null)).mode());
    }
}
