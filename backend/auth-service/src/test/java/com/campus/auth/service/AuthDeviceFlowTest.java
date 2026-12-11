package com.campus.auth.service;

import com.campus.auth.dto.LoginRequest;
import com.campus.auth.dto.TokenResponse;
import com.campus.auth.entity.SysUser;
import com.campus.auth.mapper.LoginLogMapper;
import com.campus.auth.mapper.SysPermissionMapper;
import com.campus.auth.mapper.SysUserMapper;
import com.campus.auth.mapper.SysUserRoleMapper;
import com.campus.auth.security.DeviceManager;
import com.campus.auth.security.DeviceSessionStore;
import com.campus.auth.security.InMemoryRedisTemplate;
import com.campus.auth.security.LoginAttemptGuard;
import com.campus.auth.security.TokenStore;
import com.campus.common.api.ErrorCode;
import com.campus.common.exception.BizException;
import com.campus.common.jwt.JwtConfigProperties;
import com.campus.common.jwt.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 登录/刷新/撤销的端到端设备链路。
 *
 * <p>与 {@link AuthServiceTest} 的区别：这里不 mock 设备层，用内存版 Redis 走真实键操作，
 * 因此能验证"登录写了哪些键、撤销删了哪些键、刷新后归属是否跟着换"——
 * 只 mock 设备管理器的话，这些行为一件都证明不了。
 */
class AuthDeviceFlowTest {

    private static final String ACCOUNT_A = "20210001";
    private static final String ACCOUNT_B = "20210002";
    private static final long USER_A = 10001L;
    private static final long USER_B = 10002L;

    /** 测试专用 JWT 密钥，只存在于测试代码，不得被 main 源码或 yml 引用。 */
    private static final String TEST_SECRET = "test-only-jwt-secret-key-for-unit-tests-32b";

    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private JwtTokenProvider jwt;
    private InMemoryRedisTemplate redis;
    private AuthService authService;
    private SysUserMapper userMapper;
    private SysUserRoleMapper userRoleMapper;
    private SysPermissionMapper permissionMapper;

    @BeforeEach
    void setUp() {
        JwtConfigProperties props = new JwtConfigProperties();
        // 测试专用密钥：生产侧已无默认值（缺失时启动失败），测试需自带固定值。
        props.setSecret(TEST_SECRET);
        jwt = new JwtTokenProvider(props.toProperties());

        redis = new InMemoryRedisTemplate();
        TokenStore tokenStore = new TokenStore(redis.get());
        // 单会话关闭：本类验的是 t4 的并存语义（设备列表、定点撤销），
        // 单会话顶替由 SingleSessionTakeoverTest 单独覆盖
        DeviceSessionStore store = new DeviceSessionStore(redis.get(), tokenStore, 5,
                jwt.getAccessTokenTtlSeconds(), jwt.getRefreshTokenTtlSeconds(), false);
        DeviceManager deviceManager = new DeviceManager(store);

        userMapper = mock(SysUserMapper.class);
        userRoleMapper = mock(SysUserRoleMapper.class);
        permissionMapper = mock(SysPermissionMapper.class);
        LoginAttemptGuard attemptGuard = mock(LoginAttemptGuard.class);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafka = mock(KafkaTemplate.class);

        authService = new AuthService(userMapper, userRoleMapper, permissionMapper,
                mock(LoginLogMapper.class), encoder, jwt, attemptGuard, tokenStore, deviceManager, kafka);

        when(userRoleMapper.selectRolesByUserId(anyLong())).thenReturn(List.of("STUDENT"));
        when(permissionMapper.selectCodesByRole(anyString())).thenReturn(List.of());
        // 默认只认账号 A；需要账号 B 的用例自己追加一次桩（见 twoAccountsAreIsolated），
        // 这样"哪个账号被登录"在用例里是显式的，不依赖查询条件解析
        when(userMapper.selectOne(any())).thenReturn(user(USER_A, ACCOUNT_A));
        when(userMapper.selectById(USER_A)).thenReturn(user(USER_A, ACCOUNT_A));
        when(userMapper.selectById(USER_B)).thenReturn(user(USER_B, ACCOUNT_B));
    }

    private SysUser user(long id, String account) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setAccount(account);
        user.setName("测试" + id);
        user.setPassword(encoder.encode("Campus@2026"));
        user.setRoleCode("STUDENT");
        user.setScopeType("SELF");
        user.setStatus(1);
        user.setIsDeleted(0);
        return user;
    }

    private static LoginRequest req(String account, String deviceId, String deviceName) {
        LoginRequest request = new LoginRequest();
        request.setAccount(account);
        request.setPassword("Campus@2026");
        request.setDeviceId(deviceId);
        request.setDeviceName(deviceName);
        request.setPlatform("web");
        return request;
    }

    @Test
    @DisplayName("同一账号两台设备并发登录：两条会话并存，互不顶替")
    void twoDevicesSameAccount() {
        TokenResponse laptop = authService.login(req(ACCOUNT_A, "device-laptop01", "笔记本"),
                "192.168.1.10", "Mozilla/5.0 (Windows NT 10.0) Chrome/120");
        TokenResponse phone = authService.login(req(ACCOUNT_A, "device-phone001", "手机"),
                "192.168.1.11", "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0) Safari/604.1");

        assertThat(laptop.getDeviceId()).isEqualTo("device-laptop01");
        assertThat(phone.getDeviceId()).isEqualTo("device-phone001");
        // 两台设备各自拿到不同的令牌，任一令牌都没有把另一台踢掉
        assertThat(laptop.getToken()).isNotEqualTo(phone.getToken());
        assertThat(authService.listDevices(USER_A)).hasSize(2);
        assertThat(authService.listDevices(USER_A)).extracting(d -> d.getDeviceId())
                .containsExactlyInAnyOrder("device-laptop01", "device-phone001");
    }

    @Test
    @DisplayName("不同账号并发登录互不影响：两个账号各一条会话，令牌互不干扰")
    void twoAccountsAreIsolated() {
        // 第一次查询命中 A，第二次命中 B：两条会话来自两个不同账号
        when(userMapper.selectOne(any()))
                .thenReturn(user(USER_A, ACCOUNT_A), user(USER_B, ACCOUNT_B));

        TokenResponse a = authService.login(req(ACCOUNT_A, "device-laptop01", "笔记本"), "ip-a", "ua-a");
        TokenResponse b = authService.login(req(ACCOUNT_B, "device-laptop01", "笔记本"), "ip-b", "ua-b");

        assertThat(jwt.toPrincipal(jwt.parse(a.getToken())).getUserId()).isEqualTo(USER_A);
        assertThat(jwt.toPrincipal(jwt.parse(b.getToken())).getUserId()).isEqualTo(USER_B);

        assertThat(authService.listDevices(USER_A)).hasSize(1);
        assertThat(authService.listDevices(USER_B)).hasSize(1);

        // 撤销 A 的设备不影响 B 的同名设备
        assertThat(authService.revokeDevice(USER_A, "device-laptop01")).isTrue();
        assertThat(authService.listDevices(USER_A)).isEmpty();
        assertThat(authService.listDevices(USER_B)).hasSize(1);
        assertThat(redis.hasKey("auth:blacklist:" + jwt.parse(b.getToken()).getId())).isFalse();
    }

    @Test
    @DisplayName("设备元信息：首次登录时间与最近活跃时间都落盘，重复登录不覆盖首次时间")
    void deviceMetadataRecorded() {
        TokenResponse first = authService.login(req(ACCOUNT_A, "device-laptop01", "笔记本"),
                "192.168.1.10", "Mozilla/5.0 (Windows NT 10.0) Chrome/120");
        long firstLoginAt = redis.hash(com.campus.auth.security.DeviceRedisKeys
                .deviceInfo(USER_A, first.getDeviceId())).get("firstLoginAt") == null ? 0L
                : Long.parseLong(redis.hash(com.campus.auth.security.DeviceRedisKeys
                        .deviceInfo(USER_A, first.getDeviceId())).get("firstLoginAt"));

        assertThat(firstLoginAt).isPositive();
        assertThat(redis.hash(com.campus.auth.security.DeviceRedisKeys.deviceInfo(USER_A, first.getDeviceId())))
                .containsKeys("deviceName", "platform", "firstLoginAt", "lastActiveAt", "lastIp");

        authService.login(req(ACCOUNT_A, "device-laptop01", "笔记本"), "192.168.1.99", "ua-2");
        var devices = authService.listDevices(USER_A);
        assertThat(devices).hasSize(1);
        assertThat(devices.get(0).getFirstLoginAt()).isEqualTo(firstLoginAt);
        assertThat(devices.get(0).getLastIp()).isEqualTo("192.168.1.99");
    }

    @Test
    @DisplayName("按设备撤销后：该设备 refresh 无法续期，且不牵连同账号其它设备")
    void revokeDeviceInvalidatesRefreshOnly() {
        TokenResponse laptop = authService.login(req(ACCOUNT_A, "device-laptop01", "笔记本"), "ip", "ua");
        TokenResponse phone = authService.login(req(ACCOUNT_A, "device-phone001", "手机"), "ip", "ua");

        assertThat(authService.revokeDevice(USER_A, "device-laptop01")).isTrue();

        assertThatThrownBy(() -> authService.refresh(laptop.getRefreshToken(), "ip", "ua"))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .isEqualTo(ErrorCode.TOKEN_REVOKED));
        // 撤销不是重放：同账号另一台设备仍能正常续期，就证明没有整账号下线
        TokenResponse renewed = authService.refresh(phone.getRefreshToken(), "ip", "ua");
        assertThat(renewed.getToken()).isNotBlank();
        assertThat(renewed.getDeviceId()).isEqualTo("device-phone001");
    }

    @Test
    @DisplayName("刷新后设备记录换成新令牌：再撤销时拉黑的是新 access")
    void refreshRebindsThenRevokeWorks() {
        TokenResponse laptop = authService.login(req(ACCOUNT_A, "device-laptop01", "笔记本"), "ip", "ua");
        TokenResponse renewed = authService.refresh(laptop.getRefreshToken(), "ip", "ua");
        String newAccessJti = jwt.parse(renewed.getToken()).getId();

        assertThat(redis.hasKey("auth:blacklist:" + newAccessJti)).isFalse();
        assertThat(authService.revokeDevice(USER_A, "device-laptop01")).isTrue();
        assertThat(redis.hasKey("auth:blacklist:" + newAccessJti))
                .as("撤销必须作用在刷新后新签发的 access 上").isTrue();
    }

    @Test
    @DisplayName("并发上限 5：第 6 台设备登录时挤下最久未活跃的一台")
    void concurrentLimitEvicts() {
        for (int i = 0; i < 5; i++) {
            authService.login(req(ACCOUNT_A, "device-0000000" + i, "设备" + i), "ip", "ua");
        }
        assertThat(authService.listDevices(USER_A)).hasSize(5);

        TokenResponse sixth = authService.login(req(ACCOUNT_A, "device-99999999", "新设备"), "ip", "ua");

        assertThat(sixth.getDeviceSessionLimit()).isEqualTo(5);
        var devices = authService.listDevices(USER_A);
        assertThat(devices).hasSize(5);
        assertThat(devices).extracting(d -> d.getDeviceId()).contains("device-99999999");
    }

    @Test
    @DisplayName("登录出参回带 deviceId 与并发上限，客户端据此持久化同一设备标识")
    void loginResponseCarriesDeviceInfo() {
        TokenResponse response = authService.login(req(ACCOUNT_A, "device-laptop01", "笔记本"), "ip", "ua");
        assertThat(response.getDeviceId()).isEqualTo("device-laptop01");
        assertThat(response.getDeviceSessionLimit()).isEqualTo(5);
    }

    @Test
    @DisplayName("登出只解绑当前 access，不撤销整台设备（同设备其它标签页不受影响）")
    void logoutUnbindsCurrentAccessOnly() {
        TokenResponse response = authService.login(req(ACCOUNT_A, "device-laptop01", "笔记本"), "ip", "ua");
        String jti = jwt.parse(response.getToken()).getId();

        authService.logout(USER_A, jti, 3600);

        assertThat(redis.hasKey("auth:blacklist:" + jti)).isTrue();
        assertThat(authService.listDevices(USER_A)).as("登出不等于撤销设备").hasSize(1);
    }
}
