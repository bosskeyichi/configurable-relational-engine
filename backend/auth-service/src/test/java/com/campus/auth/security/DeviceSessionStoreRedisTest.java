package com.campus.auth.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 设备会话在真实 Redis 上的行为验证。
 *
 * <p>为什么除了内存替身还要这一层：替身证明的是逻辑分支，证明不了"键真的写进了 Redis、
 * 撤销后真的查不到"。内存替身里 {@code hasKey} 由我自己实现，写错时两边一起错。
 *
 * <p>Redis 不可达时跳过而不是失败：这条用例验证的是缓存语义，
 * 与"本机有没有起 Redis"无关，把它做成硬依赖只会让没有中间件的环境红成一片。
 * 测试固定使用 db 15 并在结束时清空，避免碰到业务数据。
 */
class DeviceSessionStoreRedisTest {

    private static final String HOST = System.getenv().getOrDefault("REDIS_HOST", "127.0.0.1");
    private static final int PORT = Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379"));
    private static final long USER = 990001L;

    private LettuceConnectionFactory factory;
    private StringRedisTemplate redis;
    private DeviceSessionStore store;

    @BeforeEach
    void setUp() {
        Assumptions.assumeTrue(reachable(), "本机 " + HOST + ":" + PORT + " 没有可用的 Redis，跳过真实缓存验证");
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration(HOST, PORT);
        config.setDatabase(15);
        factory = new LettuceConnectionFactory(config);
        factory.afterPropertiesSet();
        factory.start();
        redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();
        // 用 execute 而不是自己 getConnection()：后者拿到的连接不关闭会泄漏，
        // Lettuce 连接池耗尽后后续命令要等到 60s 超时，测试表现为"莫名其妙跑了 60 秒然后断言失败"
        // 显式写成 RedisCallback：execute 有两个重载（RedisCallback / SessionCallback），
        // lambda 返回 null 时编译器无法在两者间选择
        redis.execute((org.springframework.data.redis.core.RedisCallback<Void>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        store = new DeviceSessionStore(redis, new TokenStore(redis), 2, 7200L, 604800L, false);
    }

    @AfterEach
    void tearDown() {
        if (factory != null) {
            factory.destroy();
        }
    }

    /**
     * 探测 Redis 是否可达。
     *
     * <p>两处刻意加重：一是同时试 IPv4 与 IPv6 回环——本机 Redis 可能只监听其中之一
     * （容器/WSL 转发常见），只试一个会在明明可用时判为不可达；二是重试若干次，
     * 首连偶发被拒时不要立刻放弃。判为不可达只是跳过用例，
     * 但"被跳过的用例"和"通过的用例"看起来一样安静，误判会让验证实际没发生。
     */
    private static boolean reachable() {
        for (int attempt = 0; attempt < 5; attempt++) {
            if (tryConnect(HOST) || tryConnect("localhost")) {
                return true;
            }
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static boolean tryConnect(String host) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, PORT), 2000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static DeviceSessionStore.Registration reg(String deviceId, String accessJti, String refreshJti) {
        return new DeviceSessionStore.Registration(USER, deviceId, "Windows · Chrome", "windows",
                "192.168.1.20", "Mozilla/5.0 (Windows NT 10.0) Chrome/120",
                accessJti, refreshJti, 7200L, 604800L);
    }

    @Test
    @DisplayName("真实 Redis：两台设备并存，键与 TTL 如实落盘")
    void devicesPersistedInRealRedis() {
        store.register(reg("device-real0001", "access-1", "refresh-1"));
        store.register(reg("device-real0002", "access-2", "refresh-2"));

        Set<String> members = redis.opsForSet().members(DeviceRedisKeys.deviceSet(USER));
        assertThat(members).containsExactlyInAnyOrder("device-real0001", "device-real0002");
        assertThat(redis.getExpire(DeviceRedisKeys.deviceInfo(USER, "device-real0001")))
                .as("设备元信息必须带 TTL，否则过期设备会永久留在列表里").isPositive();
        assertThat(redis.opsForHash().get(DeviceRedisKeys.deviceInfo(USER, "device-real0001"), "deviceName"))
                .isEqualTo("Windows · Chrome");

        List<DeviceSession> sessions = store.list(USER);
        assertThat(sessions).hasSize(2);
        assertThat(sessions).allSatisfy(s -> assertThat(s.firstLoginAt()).isPositive());
    }

    @Test
    @DisplayName("真实 Redis：撤销一台设备后它的 refresh 键消失、撤销标记存在、另一台不受影响")
    void revokeInRealRedis() {
        store.register(reg("device-real0001", "access-1", "refresh-1"));
        store.register(reg("device-real0002", "access-2", "refresh-2"));
        // 模拟 TokenStore 的 refresh 登记
        redis.opsForValue().set("auth:refresh:refresh-1", String.valueOf(USER));
        redis.opsForValue().set("auth:refresh:refresh-2", String.valueOf(USER));

        assertThat(store.revoke(USER, "device-real0001")).isTrue();

        assertThat(redis.hasKey("auth:refresh:refresh-1")).isFalse();
        assertThat(redis.hasKey("auth:blacklist:access-1")).isTrue();
        assertThat(redis.hasKey(DeviceRedisKeys.revokedRefresh("refresh-1"))).isTrue();
        assertThat(store.isRefreshRevoked("refresh-1")).isTrue();
        assertThat(redis.hasKey("auth:refresh:refresh-2")).isTrue();
        assertThat(redis.hasKey("auth:blacklist:access-2")).isFalse();
    }

    @Test
    @DisplayName("真实 Redis：上限 2 时第三台登录挤下最久未活跃的一台")
    void evictionInRealRedis() throws Exception {
        store.register(reg("device-real0001", "access-1", "refresh-1"));
        Thread.sleep(1100);
        store.register(reg("device-real0002", "access-2", "refresh-2"));
        Thread.sleep(1100);

        DeviceSessionStore.Registered third = store.register(reg("device-real0003", "access-3", "refresh-3"));

        assertThat(third.evictedDeviceId()).isEqualTo("device-real0001");
        assertThat(redis.opsForSet().members(DeviceRedisKeys.deviceSet(USER)))
                .containsExactlyInAnyOrder("device-real0002", "device-real0003");
    }

    /**
     * 单会话顶替在真实 Redis 上的行为（第十六轮 t53）。
     *
     * <p>内存替身已覆盖分支逻辑，这里验的是「键真的写成那个样子」：
     * 旧设备的 refresh 键被删、撤销标记键存在、设备集合只剩一台。
     * 替身里这三件事都由我自己实现，写错时两边一起错——真实 Redis 才能证伪。
     */
    @Test
    @DisplayName("真实 Redis：单会话开启后第二台登录顶掉第一台，撤销标记真实落盘")
    void singleSessionTakeoverInRealRedis() {
        DeviceSessionStore single = new DeviceSessionStore(redis, new TokenStore(redis), 5,
                7200L, 604800L, true);

        single.register(reg("device-single01", "access-s1", "refresh-s1"));
        DeviceSessionStore.Registered second =
                single.register(reg("device-single02", "access-s2", "refresh-s2"));

        assertThat(second.evictedDeviceId()).isEqualTo("device-single01");
        // 只剩新设备
        assertThat(redis.opsForSet().members(DeviceRedisKeys.deviceSet(USER)))
                .containsExactly("device-single02");
        // 旧设备的 refresh 键被删
        assertThat(redis.hasKey(DeviceRedisKeys.deviceRefresh(USER, "device-single01")))
                .as("旧设备 refresh 键必须删除，否则它仍能续期").isFalse();
        // 撤销标记真实存在——这是「被撤销 ≠ 重放」的落点
        assertThat(redis.hasKey(DeviceRedisKeys.revokedRefresh("refresh-s1")))
                .as("撤销标记必须真实写进 Redis；没有它，旧 refresh 再来会被判重放并踢掉整个账号")
                .isTrue();
        // 新设备未被波及
        assertThat(redis.hasKey(DeviceRedisKeys.revokedRefresh("refresh-s2"))).isFalse();
        assertThat(redis.opsForValue().get(DeviceRedisKeys.deviceRefresh(USER, "device-single02")))
                .isEqualTo("refresh-s2");
    }
}
