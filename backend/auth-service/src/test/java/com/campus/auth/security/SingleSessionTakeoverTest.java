package com.campus.auth.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 单会话顶替（第十六轮 t53）：新登录顶掉该账号全部旧设备。
 *
 * <h3>与 {@link DeviceSessionStoreTest} 的关系</h3>
 * 那个类验的是 t4 的并存语义（默认路径，作为回归防线）；本类验单会话开启后的语义。
 * 两个开关值是同一份代码的两条分支，必须都有断言——只测新分支会让"关掉开关是否还能回到旧行为"
 * 无人验证，那正是切换语义时最容易漏的地方。
 *
 * <h3>三条必须分开的路径（本类的核心）</h3>
 * <ol>
 *   <li><b>顶替</b>走 {@code revoke}：拉黑 access + 作废 refresh <b>并写撤销标记</b>；</li>
 *   <li><b>强制下线/禁用</b>走 {@code clearAll}：只清记录，<b>不写标记</b>（用户要能立刻重登）；</li>
 *   <li><b>重放</b>靠"令牌已被消费"判定，与撤销标记无关。</li>
 * </ol>
 * t4 踩过的坑是把 1 和 3 混在一起：被顶替设备的旧 refresh 再来时若落进重放判定，
 * 会 kickAll 把整个账号踢下线——踢一台变成踢全部，且用户再也登不进去。
 */
class SingleSessionTakeoverTest {

    private static final long USER_A = 10001L;
    private static final long USER_B = 20002L;
    private static final long ACCESS_TTL = 7200L;
    private static final long REFRESH_TTL = 604800L;

    private DeviceSessionStore store(InMemoryRedisTemplate redis, boolean singleSession) {
        // maxSessions 传 5：单会话开启时它应当不再起作用，用 5 而不是 1 正是为了证明这一点。
        return new DeviceSessionStore(redis.get(), new TokenStore(redis.get()), 5,
                ACCESS_TTL, REFRESH_TTL, singleSession);
    }

    private static DeviceSessionStore.Registration reg(long userId, String deviceId,
                                                       String accessJti, String refreshJti) {
        return new DeviceSessionStore.Registration(userId, deviceId, "Windows · Chrome", "windows",
                "192.168.1.10", "Mozilla/5.0 (Windows NT 10.0) Chrome/120", accessJti, refreshJti,
                ACCESS_TTL, REFRESH_TTL);
    }

    // ---------------------------------------------------------------- 顶替生效

    @Test
    @DisplayName("单会话开启：第二台登录后只剩新设备，旧设备记录被清空")
    void secondLoginReplacesFirst() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, true);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        DeviceSessionStore.Registered second =
                store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        assertThat(second.evictedDeviceId())
                .as("出参要说明顶掉了谁，前端才能提示「已从另一台设备退出」")
                .isEqualTo("device-aaaa1111");
        assertThat(redis.setMembers(DeviceRedisKeys.deviceSet(USER_A)))
                .containsExactly("device-bbbb2222");
        assertThat(store.list(USER_A)).extracting(DeviceSession::deviceId)
                .containsExactly("device-bbbb2222");
    }

    @Test
    @DisplayName("旧设备的 access jti 被拉黑：网关据此拒绝（这是「立即失效」的落点）")
    void oldAccessJtiBlacklisted() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, true);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        // 撤销的实现把 access jti 交给 TokenStore.blacklist，键名由 TokenStore 决定；
        // 这里断言"某个键里出现了 a1"，避免把 TokenStore 的键格式复制进测试（格式变了要改两处）
        assertThat(redis.allKeys())
                .as("旧 access jti 必须进黑名单，否则它在自然过期前仍能通过网关")
                .anyMatch(k -> k.contains("a1"));
    }

    @Test
    @DisplayName("旧设备的 refresh jti 被作废并打上撤销标记（不是重放判定）")
    void oldRefreshMarkedRevokedNotReplay() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, true);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        // 关键断言：撤销标记存在 → AuthService.refresh 走"这台被撤销了"分支（20003，只拒这一次），
        // 不会落到 consumeRefresh 失败 → kickAll 把新登录的这台也踢掉
        assertThat(store.isRefreshRevoked("r1"))
                .as("被顶替设备的 refresh 必须有撤销标记，否则会被误判为重放并踢掉整个账号")
                .isTrue();
        assertThat(redis.hasKey(DeviceRedisKeys.revokedRefresh("r1"))).isTrue();
    }

    @Test
    @DisplayName("新设备本身正常：记录存在、令牌归属正确、未被自己的顶替波及")
    void newDeviceUsable() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, true);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        assertThat(store.list(USER_A)).hasSize(1);
        assertThat(store.deviceIdOfAccess("a2")).isEqualTo("device-bbbb2222");
        assertThat(store.deviceIdOfRefresh("r2")).isEqualTo("device-bbbb2222");
        assertThat(store.isRefreshRevoked("r2"))
                .as("新设备的 refresh 不能被标成已撤销，否则它自己下次刷新就失败了")
                .isFalse();
    }

    @Test
    @DisplayName("三台依次登录：每次只剩最新那台，中间设备也被顶掉")
    void threeLoginsLeaveOnlyLatest() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, true);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));
        store.register(reg(USER_A, "device-cccc3333", "a3", "r3"));

        assertThat(redis.setMembers(DeviceRedisKeys.deviceSet(USER_A)))
                .containsExactly("device-cccc3333");
        // 前两台的 refresh 都该被标撤销
        assertThat(store.isRefreshRevoked("r1")).isTrue();
        assertThat(store.isRefreshRevoked("r2")).isTrue();
        assertThat(store.isRefreshRevoked("r3")).isFalse();
    }

    // ---------------------------------------------------------------- 账号隔离（核心）

    @Test
    @DisplayName("只有该账号受影响：另一个账号的会话完全不受牵连")
    void otherAccountUnaffected() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, true);

        // B 先登录两台（B 自己也是单会话，所以只剩后一台）
        store.register(reg(USER_B, "device-bbbb2222", "b1", "rb1"));
        store.register(reg(USER_B, "device-zzzz9999", "b2", "rb2"));
        // A 再登录，触发 A 的顶替
        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-cccc3333", "a2", "r2"));

        assertThat(store.list(USER_B)).extracting(DeviceSession::deviceId)
                .as("A 的顶替不能动 B 的设备")
                .containsExactly("device-zzzz9999");
        assertThat(store.isRefreshRevoked("rb2"))
                .as("B 当前设备的 refresh 不能被 A 的登录波及")
                .isFalse();
        assertThat(store.deviceIdOfAccess("b2")).isEqualTo("device-zzzz9999");
    }

    // ---------------------------------------------------------------- 回归防线

    @Test
    @DisplayName("单会话关闭：回到 t4 的并存语义，两台都在")
    void disabledKeepsCoexistence() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, false);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        DeviceSessionStore.Registered second =
                store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        assertThat(second.evictedDeviceId()).isNull();
        assertThat(redis.setMembers(DeviceRedisKeys.deviceSet(USER_A)))
                .containsExactlyInAnyOrder("device-aaaa1111", "device-bbbb2222");
        assertThat(store.isRefreshRevoked("r1"))
                .as("并存语义下不得给旧设备打撤销标记")
                .isFalse();
    }

    @Test
    @DisplayName("单会话开启时 max-sessions 不再生效：上限设 5，第二台登录仍顶掉第一台")
    void maxSessionsIrrelevantWhenSingleSession() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        // 构造器里 maxSessions 固定传 5，若单会话没生效，两台会并存
        DeviceSessionStore store = store(redis, true);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        assertThat(store.list(USER_A))
                .as("单会话的约束是「只剩一台」，与 max-sessions 的上限无关")
                .hasSize(1);
    }

    // ---------------------------------------------------------------- 强制下线路径不受影响

    @Test
    @DisplayName("clearAll 不写撤销标记：强制下线后用户能立刻重新登录")
    void clearAllWritesNoRevokeMarker() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, true);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        int cleared = store.clearAll(USER_A);

        assertThat(cleared).isEqualTo(1);
        assertThat(redis.setMembers(DeviceRedisKeys.deviceSet(USER_A))).isEmpty();
        assertThat(store.isRefreshRevoked("r1"))
                .as("强制下线若写了撤销标记，该设备的历史 refresh 会被永久判为已撤销，"
                        + "用户重新登录后仍可能撞上——那是 t4 明确要求不做的")
                .isFalse();
    }

    @Test
    @DisplayName("顶替后重新登录成功：新会话登记正常，不会被自己的历史标记挡住")
    void reloginAfterTakeoverWorks() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, true);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));
        // 回到第一台重新登录（模拟"我换回电脑了"）
        DeviceSessionStore.Registered again =
                store.register(reg(USER_A, "device-aaaa1111", "a3", "r3"));

        assertThat(again.session().deviceId()).isEqualTo("device-aaaa1111");
        assertThat(store.list(USER_A)).extracting(DeviceSession::deviceId)
                .containsExactly("device-aaaa1111");
        assertThat(store.isRefreshRevoked("r3"))
                .as("重新登录拿到的新 refresh 必须是可用的，不能被 r1 的历史标记牵连")
                .isFalse();
        // r2 是被这次顶替掉的
        assertThat(store.isRefreshRevoked("r2")).isTrue();
    }

    @Test
    @DisplayName("同 deviceId 重复登录不触发顶替（那台设备本来就在）")
    void sameDeviceReloginDoesNotEvict() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = store(redis, true);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        DeviceSessionStore.Registered again =
                store.register(reg(USER_A, "device-aaaa1111", "a2", "r2"));

        assertThat(again.evictedDeviceId())
                .as("同一台设备重新登录不该把自己顶掉")
                .isNull();
        assertThat(store.list(USER_A)).hasSize(1);
        // 令牌归属换成了新的那一对
        assertThat(store.deviceIdOfRefresh("r2")).isEqualTo("device-aaaa1111");
    }
}
