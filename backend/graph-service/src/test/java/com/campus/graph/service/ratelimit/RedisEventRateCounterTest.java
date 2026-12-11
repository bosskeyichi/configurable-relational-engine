package com.campus.graph.service.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Redis 共享计数（§104 E3-4）。
 *
 * <p><b>本机没有 Redis，这组用例用共享的假后端验证语义，不是真实 Redis 集成测试。</b>
 * 它要证明的是「两个实例连同一个计数后端时，合计不超过上限」这条逻辑成立；
 * 真实 Redis 上的 INCR/EXPIRE 行为属于部署验证，已在报告里如实标注未实测。
 * 把替身测试说成 Redis 实测，等于把「未验证」包装成「已验证」。
 *
 * <p>替身之所以够用：这段代码对 Redis 的全部依赖只有 increment / expire / getExpire / keys / delete，
 * 语义都在这些命令上，没有依赖 Redis 特有的原子性组合。
 */
class RedisEventRateCounterTest {

    private StringRedisTemplate redis;
    private ValueOperations<String, String> ops;
    /** 假后端：key -> 计数，两个 counter 实例共享它来模拟「同一个 Redis」。 */
    private Map<String, AtomicLong> store;
    private Map<String, Long> expireCalls;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        ops = mock(ValueOperations.class);
        store = new ConcurrentHashMap<>();
        expireCalls = new ConcurrentHashMap<>();

        when(redis.opsForValue()).thenReturn(ops);
        when(ops.increment(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            return store.computeIfAbsent(key, k -> new AtomicLong()).incrementAndGet();
        });
        // 默认「有 TTL」，避免每次 INCR 都触发补设过期
        when(redis.getExpire(anyString())).thenReturn(50L);
    }

    private RedisEventRateCounter counter() {
        return new RedisEventRateCounter(redis);
    }

    @Test
    @DisplayName("R-01 两个实例共享同一后端时计数连续：合计等于各自调用次数之和")
    void twoInstancesShareCounter() {
        RedisEventRateCounter a = counter();
        RedisEventRateCounter b = counter();

        assertEquals(1L, a.incrementAndGet("tenant:default", 60));
        assertEquals(2L, b.incrementAndGet("tenant:default", 60));
        assertEquals(3L, a.incrementAndGet("tenant:default", 60));
    }

    @Test
    @DisplayName("R-02 多实例合计不超上限：上限 3 时两个实例各自调用也只在第 4 次才超")
    void multiInstanceAggregateRespectsLimit() {
        RedisEventRateCounter a = counter();
        RedisEventRateCounter b = counter();
        int max = 3;
        int rejected = 0;
        for (int i = 0; i < 2; i++) {
            if (a.incrementAndGet("tenant:default", 60) > max) rejected++;
            if (b.incrementAndGet("tenant:default", 60) > max) rejected++;
        }
        // 4 次里只有第 4 次超过 3；若两实例各算各的，这里会是 0（都以为是 2）
        assertEquals(1, rejected);
    }

    @Test
    @DisplayName("R-03 计数键带窗口序号与租户：不同租户、不同窗口互不影响")
    void keyCarriesWindowAndTenant() {
        RedisEventRateCounter a = counter();
        a.incrementAndGet("tenant:a", 60);
        a.incrementAndGet("tenant:b", 60);

        assertEquals(2, store.size(), "两个租户应落在两个 key 上：" + store.keySet());
        assertTrue(store.keySet().stream().allMatch(k -> k.startsWith("graph:ratelimit:events:")),
                "key 前缀要能与业务 key 分开：" + store.keySet());
        assertTrue(store.keySet().stream().anyMatch(k -> k.endsWith(":tenant:a")),
                "key 要带租户，否则所有租户共用一份配额：" + store.keySet());
    }

    @Test
    @DisplayName("R-04 首次计数与 TTL 缺失时补设过期，避免 key 永驻")
    void expireIsSetWhenFirstOrMissing() {
        when(redis.getExpire(anyString())).thenReturn(-1L);
        RedisEventRateCounter a = counter();
        a.incrementAndGet("tenant:default", 60);
        a.incrementAndGet("tenant:default", 60);

        // getExpire=-1 表示无过期，每次 INCR 后都会补设；至少调用过一次即可
        org.mockito.Mockito.verify(redis, org.mockito.Mockito.atLeastOnce())
                .expire(anyString(), any());
    }

    @Test
    @DisplayName("R-05 mode 如实返回 redis，不能报成 local")
    void modeIsRedis() {
        assertEquals("redis", counter().mode());
    }

    @Test
    @DisplayName("R-06 窗口长度非法时立即失败，不静默生成一个永不翻页的 key")
    void rejectsNonPositiveWindow() {
        RedisEventRateCounter a = counter();
        assertThrows(IllegalArgumentException.class, () -> a.incrementAndGet("tenant:x", 0));
        assertThrows(IllegalArgumentException.class, () -> a.incrementAndGet("tenant:x", -1));
    }

    @Test
    @DisplayName("R-07 构造缺少 Redis 模板时拒绝，不在运行期才空指针")
    void requiresTemplate() {
        assertThrows(IllegalArgumentException.class, () -> new RedisEventRateCounter(null));
    }
}
