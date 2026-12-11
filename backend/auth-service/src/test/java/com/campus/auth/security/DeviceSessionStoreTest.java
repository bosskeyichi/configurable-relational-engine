package com.campus.auth.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 设备会话存储：多设备并存、并发上限、定点撤销、账号隔离。
 *
 * <p>这些断言都打在 Redis 键的实际状态上（集合成员、哈希字段、撤销标记），
 * 而不是只看方法返回值：返回值对了但键写错位置，设备列表照样查不出东西。
 */
class DeviceSessionStoreTest {

    private static final long USER_A = 10001L;
    private static final long USER_B = 20002L;
    private static final long ACCESS_TTL = 7200L;
    private static final long REFRESH_TTL = 604800L;

    private DeviceSessionStore store(InMemoryRedisTemplate redis, int maxSessions) {
        return store(redis, maxSessions, false);
    }

    /**
     * @param singleSession 单会话开关（第十六轮 t53）。默认 false = t4 的并存语义，
     *                      现有用例全部走这条，作为「改语义没破坏旧行为」的回归防线。
     */
    private DeviceSessionStore store(InMemoryRedisTemplate redis, int maxSessions, boolean singleSession) {
        return new DeviceSessionStore(redis.get(), new TokenStore(redis.get()), maxSessions,
                ACCESS_TTL, REFRESH_TTL, singleSession);
    }

    private static DeviceSessionStore.Registration reg(long userId, String deviceId, String accessJti,
                                                       String refreshJti) {
        return new DeviceSessionStore.Registration(userId, deviceId, "Windows · Chrome", "windows",
                "192.168.1.10", "Mozilla/5.0 (Windows NT 10.0) Chrome/120", accessJti, refreshJti,
                ACCESS_TTL, REFRESH_TTL);
    }

    @Test
    @DisplayName("同一账号两台设备并存：两条会话都在，首次登录时间各自保留")
    void twoDevicesCoexist() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, 5);

        DeviceSessionStore.Registered first = store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        DeviceSessionStore.Registered second = store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        assertThat(first.evictedDeviceId()).isNull();
        assertThat(second.evictedDeviceId()).as("未达上限时不得挤掉任何设备").isNull();
        assertThat(redis.setMembers(DeviceRedisKeys.deviceSet(USER_A)))
                .containsExactlyInAnyOrder("device-aaaa1111", "device-bbbb2222");

        List<DeviceSession> sessions = store.list(USER_A);
        assertThat(sessions).hasSize(2);
        assertThat(sessions).extracting(DeviceSession::deviceId)
                .containsExactlyInAnyOrder("device-aaaa1111", "device-bbbb2222");
        assertThat(sessions).allSatisfy(s -> {
            assertThat(s.firstLoginAt()).isPositive();
            assertThat(s.lastActiveAt()).isPositive();
            assertThat(s.deviceName()).isEqualTo("Windows · Chrome");
            assertThat(s.platform()).isEqualTo("windows");
        });
    }

    @Test
    @DisplayName("同设备重复登录：首次登录时间不被覆盖，只更新最近活跃时间")
    void reloginKeepsFirstLoginAt() throws Exception {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, 5);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        long firstLoginAt = Long.parseLong(redis.hash(
                DeviceRedisKeys.deviceInfo(USER_A, "device-aaaa1111")).get("firstLoginAt"));
        Thread.sleep(5);
        store.register(reg(USER_A, "device-aaaa1111", "a9", "r9"));

        List<DeviceSession> sessions = store.list(USER_A);
        assertThat(sessions).hasSize(1);
        assertThat(sessions.get(0).firstLoginAt()).isEqualTo(firstLoginAt);
        assertThat(sessions.get(0).lastActiveAt()).isGreaterThanOrEqualTo(firstLoginAt);
        // 同一台设备重新登录后，设备记录的令牌归属换成新的那一对
        assertThat(redis.value(DeviceRedisKeys.deviceRefresh(USER_A, "device-aaaa1111"))).isEqualTo("r9");
    }

    @Test
    @DisplayName("并发上限：第 3 台登录时挤下最久未活跃的那台，并撤销它的令牌")
    void evictsLeastRecentlyActive() throws Exception {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, 2);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        Thread.sleep(3);
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));
        Thread.sleep(3);
        // 让第一台刷新一次，活跃时间变成最新
        store.touch(USER_A, "device-aaaa1111", "192.168.1.10", null);
        Thread.sleep(3);

        DeviceSessionStore.Registered third = store.register(reg(USER_A, "device-cccc3333", "a3", "r3"));

        assertThat(third.evictedDeviceId()).as("超限时必须挤掉一台").isEqualTo("device-bbbb2222");
        assertThat(redis.setMembers(DeviceRedisKeys.deviceSet(USER_A)))
                .containsExactlyInAnyOrder("device-aaaa1111", "device-cccc3333");
        // 被挤下线的设备：access 进黑名单、refresh 被删且打上撤销标记
        assertThat(redis.hasKey("auth:blacklist:a2")).isTrue();
        assertThat(redis.hasKey("auth:refresh:r2")).isFalse();
        assertThat(redis.hasKey(DeviceRedisKeys.revokedRefresh("r2"))).isTrue();
    }

    @Test
    @DisplayName("上限 ≤0 表示不限制，第 3 台登录不挤任何设备")
    void zeroLimitMeansUnlimited() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, 0);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));
        DeviceSessionStore.Registered third = store.register(reg(USER_A, "device-cccc3333", "a3", "r3"));

        assertThat(third.evictedDeviceId()).isNull();
        assertThat(store.list(USER_A)).hasSize(3);
    }

    @Test
    @DisplayName("定点撤销：只失效目标设备的 access/refresh，同账号另一台设备不受影响")
    void revokeOneDeviceOnly() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, 5);
        // 真实链路上 refresh 登记由 TokenStore 完成，这里补上，否则"删除 refresh 键"无从验证
        TokenStore tokenStore = new TokenStore(redis.get());
        tokenStore.registerRefresh("r1", USER_A, REFRESH_TTL);
        tokenStore.registerRefresh("r2", USER_A, REFRESH_TTL);
        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        assertThat(store.revoke(USER_A, "device-aaaa1111")).isTrue();

        assertThat(redis.hasKey("auth:blacklist:a1")).as("被撤销设备的 access 必须进黑名单").isTrue();
        assertThat(redis.hasKey("auth:refresh:r1")).as("被撤销设备的 refresh 必须被删除").isFalse();
        assertThat(store.isRefreshRevoked("r1")).as("撤销标记用于把重放判定与撤销区分开").isTrue();

        assertThat(redis.hasKey("auth:blacklist:a2")).as("另一台设备的 access 不得被拉黑").isFalse();
        assertThat(redis.hasKey("auth:refresh:r2")).as("另一台设备的 refresh 必须保留").isTrue();

        assertThat(store.list(USER_A)).extracting(DeviceSession::deviceId).containsExactly("device-bbbb2222");
    }

    @Test
    @DisplayName("强制下线清空设备记录：列表清空、归属键删除，但不写撤销标记（否则用户重新登录会被判重放）")
    void clearAllRemovesDevicesWithoutRevokeMarker() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, 5);
        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        assertThat(store.clearAll(USER_A)).isEqualTo(2);

        assertThat(store.list(USER_A)).isEmpty();
        assertThat(store.deviceIdOfAccess("a1")).isNull();
        assertThat(store.deviceIdOfRefresh("r1")).isNull();
        assertThat(store.isRefreshRevoked("r1"))
                .as("强制下线不等于撤销：不应留下撤销标记").isFalse();
        // 另一个账号的记录不受影响
        store.register(reg(USER_B, "device-cccc3333", "b1", "b2"));
        assertThat(store.list(USER_B)).hasSize(1);
    }

    @Test
    @DisplayName("撤销不存在的设备返回 false，不写任何黑名单")
    void revokeUnknownDevice() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, 5);
        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));

        assertThat(store.revoke(USER_A, "device-zzzz9999")).isFalse();
        assertThat(redis.hasKey("auth:blacklist:a1")).isFalse();
    }

    @Test
    @DisplayName("账号隔离：两个账号用同一个 deviceId 各自一条会话，撤销一个不影响另一个")
    void accountsAreIsolated() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, 5);

        TokenStore tokenStore = new TokenStore(redis.get());
        tokenStore.registerRefresh("r1", USER_A, REFRESH_TTL);
        tokenStore.registerRefresh("b2", USER_B, REFRESH_TTL);
        store.register(reg(USER_A, "device-shared01", "a1", "r1"));
        store.register(reg(USER_B, "device-shared01", "b1", "b2"));

        assertThat(store.list(USER_A)).hasSize(1);
        assertThat(store.list(USER_B)).hasSize(1);
        assertThat(store.deviceIdOfRefresh("r1")).isEqualTo("device-shared01");
        assertThat(store.deviceIdOfRefresh("b2")).isEqualTo("device-shared01");

        store.revoke(USER_A, "device-shared01");

        assertThat(store.list(USER_A)).isEmpty();
        assertThat(store.list(USER_B)).as("另一个账号的同名设备不受影响").hasSize(1);
        assertThat(redis.hasKey("auth:blacklist:b1")).isFalse();
        assertThat(redis.hasKey("auth:refresh:b2")).isTrue();
    }

    @Test
    @DisplayName("非法 deviceId 由服务端重新生成：冒号会串味 Redis 键，必须挡住")
    void illegalDeviceIdRegenerated() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, 5);

        DeviceSessionStore.Registered registered = store.register(reg(USER_A, "bad:id:1", "a1", "r1"));

        assertThat(registered.session().deviceId()).doesNotContain(":").hasSizeGreaterThanOrEqualTo(8);
        assertThat(redis.setMembers(DeviceRedisKeys.deviceSet(USER_A)))
                .containsExactly(registered.session().deviceId());
    }

    @Test
    @DisplayName("刷新后重绑令牌：撤销设备时拉黑的是新签发的 access，而不是早已过期的旧 jti")
    void rebindTokensMovesOwnership() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, 5);
        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));

        store.rebindTokens(USER_A, "device-aaaa1111", "a2", "r2", ACCESS_TTL, REFRESH_TTL);

        assertThat(store.deviceIdOfAccess("a2")).isEqualTo("device-aaaa1111");
        assertThat(store.deviceIdOfRefresh("r2")).isEqualTo("device-aaaa1111");
        assertThat(store.deviceIdOfAccess("a1")).as("旧 access 的归属应被清理").isNull();

        store.revoke(USER_A, "device-aaaa1111");
        assertThat(redis.hasKey("auth:blacklist:a2")).isTrue();
        assertThat(store.isRefreshRevoked("r2")).isTrue();
    }

    @Test
    @DisplayName("Redis 不可用时列表降级为空而不是抛错（登录链路不因缓存故障瘫痪）")
    void listDegradesWhenRedisDown() {
        org.springframework.data.redis.core.StringRedisTemplate broken =
                org.mockito.Mockito.mock(org.springframework.data.redis.core.StringRedisTemplate.class);
        org.mockito.Mockito.when(broken.opsForSet())
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("down"));
        DeviceSessionStore store = new DeviceSessionStore(broken, new TokenStore(broken), 5,
                ACCESS_TTL, REFRESH_TTL, false);

        assertThat(store.list(USER_A)).isEmpty();
    }
}
