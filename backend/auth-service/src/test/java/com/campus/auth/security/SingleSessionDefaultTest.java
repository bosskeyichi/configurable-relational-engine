package com.campus.auth.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 单会话的<b>默认值</b>行为（第十六轮 t63）。
 *
 * <h3>为什么单独一个测试类</h3>
 * {@link SingleSessionTakeoverTest} 每条用例都显式传 {@code true}/{@code false}，
 * 验的是两个分支的逻辑。但「默认值是哪个」这件事它证明不了——
 * 显式传参绕开了 {@code @Value} 的默认值，把默认值改错了那些用例照样全绿。
 *
 * <p>本类的做法：构造时不传那个参数（走 {@code @Value} 的默认值），断言默认语义是顶替。
 * 这是「默认值被改回 false」时唯一会红的防线。
 *
 * <h3>为什么用反射拿默认值而不是读 yml</h3>
 * yml 与 Java 默认值必须同步，但两者是独立的声明。这里直接读注解上的字面量，
 * 验的是「代码里的默认值」；yml 由 {@code AuthDeviceFlowTest} 的 Spring 装配路径覆盖。
 */
class SingleSessionDefaultTest {

    private static final long USER_A = 10001L;
    private static final long USER_B = 20002L;
    private static final long ACCESS_TTL = 7200L;
    private static final long REFRESH_TTL = 604800L;

    /**
     * 走 {@code @Value} 默认值的构造：<b>不传</b> singleSession。
     *
     * <p>Spring 在容器里注入时，缺失该配置项会取注解上的默认值；测试里手工传同一个值，
     * 等价于「没设任何环境变量」的部署。
     */
    private static boolean defaultOfSingleSession() {
        try {
            java.lang.reflect.Constructor<?>[] ctors = DeviceSessionStore.class.getConstructors();
            for (java.lang.reflect.Constructor<?> c : ctors) {
                java.lang.annotation.Annotation[][] annos = c.getParameterAnnotations();
                for (int i = 0; i < annos.length; i++) {
                    for (java.lang.annotation.Annotation a : annos[i]) {
                        if (a instanceof org.springframework.beans.factory.annotation.Value v) {
                            String expr = v.value();
                            if (expr.contains("single-session")) {
                                int colon = expr.lastIndexOf(':');
                                if (colon < 0) {
                                    throw new AssertionError("默认值缺失：" + expr);
                                }
                                String raw = expr.substring(colon + 1).replace("}", "").trim();
                                return Boolean.parseBoolean(raw);
                            }
                        }
                    }
                }
            }
            throw new AssertionError("没找到 single-session 的 @Value 声明");
        } catch (RuntimeException e) {
            throw e;
        }
    }

    @Test
    @DisplayName("默认值必须是 true：评审确认「希望默认就顶替」")
    void defaultIsTrue() {
        assertThat(defaultOfSingleSession())
                .as("默认值被改回 false 时这条会红——它是默认语义的唯一防线")
                .isTrue();
    }

    @Test
    @DisplayName("默认档（不设任何环境变量）：新登录顶掉旧设备，只剩一台")
    void defaultModeTakesOver() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        // 用从注解读出的默认值构造，等价于「部署方没设 AUTH_DEVICE_SINGLE_SESSION」
        DeviceSessionStore store = new DeviceSessionStore(redis.get(), new TokenStore(redis.get()),
                5, ACCESS_TTL, REFRESH_TTL, defaultOfSingleSession());

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        DeviceSessionStore.Registered second =
                store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        assertThat(second.evictedDeviceId()).isEqualTo("device-aaaa1111");
        assertThat(store.list(USER_A)).extracting(DeviceSession::deviceId)
                .containsExactly("device-bbbb2222");
    }

    @Test
    @DisplayName("默认档：旧设备 access 进黑名单、refresh 打撤销标记（不是重放）")
    void defaultModeRevokesOldDevice() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = new DeviceSessionStore(redis.get(), new TokenStore(redis.get()),
                5, ACCESS_TTL, REFRESH_TTL, defaultOfSingleSession());

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        // 旧 access 进了黑名单（网关据此返回 401/20003）
        assertThat(redis.allKeys()).anyMatch(k -> k.contains("a1"));
        // 旧 refresh 有撤销标记 → AuthService.refresh 走「被撤销」分支，不整账号下线
        assertThat(store.isRefreshRevoked("r1")).isTrue();
        // 新设备未被波及
        assertThat(store.isRefreshRevoked("r2")).isFalse();
    }

    @Test
    @DisplayName("默认档：另一账号完全不受影响")
    void defaultModeKeepsOtherAccountIntact() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = new DeviceSessionStore(redis.get(), new TokenStore(redis.get()),
                5, ACCESS_TTL, REFRESH_TTL, defaultOfSingleSession());

        store.register(reg(USER_B, "device-bbbb2222", "b1", "rb1"));
        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-cccc3333", "a2", "r2"));

        assertThat(store.list(USER_B)).extracting(DeviceSession::deviceId)
                .containsExactly("device-bbbb2222");
        assertThat(store.isRefreshRevoked("rb1"))
                .as("A 的顶替不能波及 B 的会话")
                .isFalse();
    }

    @Test
    @DisplayName("默认档：顶替后重新登录成功，没被判重放")
    void defaultModeAllowsRelogin() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        DeviceSessionStore store = new DeviceSessionStore(redis.get(), new TokenStore(redis.get()),
                5, ACCESS_TTL, REFRESH_TTL, defaultOfSingleSession());

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));
        // 回到第一台重新登录
        DeviceSessionStore.Registered again =
                store.register(reg(USER_A, "device-aaaa1111", "a3", "r3"));

        assertThat(again.session().deviceId()).isEqualTo("device-aaaa1111");
        assertThat(store.isRefreshRevoked("r3"))
                .as("重新登录拿到的新 refresh 必须可用；若被历史标记牵连，用户就再也登不进来")
                .isFalse();
        assertThat(store.list(USER_A)).extracting(DeviceSession::deviceId)
                .containsExactly("device-aaaa1111");
    }

    @Test
    @DisplayName("显式 AUTH_DEVICE_SINGLE_SESSION=false：回到并存语义（回归防线）")
    void explicitFalseRestoresCoexistence() {
        InMemoryRedisTemplate redis = new InMemoryRedisTemplate();
        // 显式传 false，等价于部署方设了 AUTH_DEVICE_SINGLE_SESSION=false
        DeviceSessionStore store = new DeviceSessionStore(redis.get(), new TokenStore(redis.get()),
                5, ACCESS_TTL, REFRESH_TTL, false);

        store.register(reg(USER_A, "device-aaaa1111", "a1", "r1"));
        DeviceSessionStore.Registered second =
                store.register(reg(USER_A, "device-bbbb2222", "a2", "r2"));

        assertThat(second.evictedDeviceId()).isNull();
        assertThat(store.list(USER_A)).extracting(DeviceSession::deviceId)
                .containsExactlyInAnyOrder("device-aaaa1111", "device-bbbb2222");
        assertThat(store.isRefreshRevoked("r1")).isFalse();
    }

    private static DeviceSessionStore.Registration reg(long userId, String deviceId,
                                                       String accessJti, String refreshJti) {
        return new DeviceSessionStore.Registration(userId, deviceId, "Windows · Chrome", "windows",
                "192.168.1.10", "Mozilla/5.0 (Windows NT 10.0) Chrome/120", accessJti, refreshJti,
                ACCESS_TTL, REFRESH_TTL);
    }
}
