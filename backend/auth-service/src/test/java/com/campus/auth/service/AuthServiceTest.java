package com.campus.auth.service;

import com.campus.auth.dto.LoginRequest;
import com.campus.auth.entity.SysUser;
import com.campus.auth.mapper.LoginLogMapper;
import com.campus.auth.mapper.SysPermissionMapper;
import com.campus.auth.mapper.SysUserMapper;
import com.campus.auth.mapper.SysUserRoleMapper;
import com.campus.auth.security.DeviceManager;
import com.campus.auth.security.DeviceSessionStore;
import com.campus.auth.security.LoginAttemptGuard;
import com.campus.auth.security.TokenStore;
import com.campus.common.api.ErrorCode;
import com.campus.common.exception.BizException;
import com.campus.common.jwt.JwtConfigProperties;
import com.campus.common.jwt.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 登录链路单测：ADR-15 账号锁定、BCrypt 校验、防枚举、令牌签发与 Redis 登记。
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock private SysUserMapper userMapper;
    @Mock private SysUserRoleMapper userRoleMapper;
    @Mock private SysPermissionMapper permissionMapper;
    @Mock private LoginLogMapper loginLogMapper;
    @Mock private LoginAttemptGuard attemptGuard;
    @Mock private TokenStore tokenStore;
    @Mock private DeviceManager deviceManager;
    @Mock private KafkaTemplate<String, Object> kafkaTemplate;

    /** 测试专用 JWT 密钥，见上方 setUp 的说明。 */
    private static final String TEST_SECRET = "test-only-jwt-secret-key-for-unit-tests-32b";

    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private JwtTokenProvider jwt;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        JwtConfigProperties props = new JwtConfigProperties();
        // 测试专用密钥：生产侧已无默认值（缺失时启动失败），测试需自带固定值。
        // 该串只存在于测试代码，不得被 main 源码或 yml 引用。
        props.setSecret(TEST_SECRET);
        jwt = new JwtTokenProvider(props.toProperties());
        authService = new AuthService(userMapper, userRoleMapper, permissionMapper, loginLogMapper,
                encoder, jwt, attemptGuard, tokenStore, deviceManager, kafkaTemplate);
        // 设备登记的细节由 AuthDeviceFlowTest 用真实存储覆盖；这里只关心登录主链路不因它中断，
        // 所以用 lenient：大量用例根本走不到签发环节
        org.mockito.Mockito.lenient().when(deviceManager.register(anyLong(), any(), any(), any(),
                        any(), any(), any(), any()))
                .thenReturn(new DeviceSessionStore.Registered(
                        new com.campus.auth.security.DeviceSession("device-aaaa1111", "Windows · Chrome",
                                "windows", 1_700_000_000_000L, 1_700_000_000_000L, "ip", "ua"), null));
        org.mockito.Mockito.lenient().when(deviceManager.getMaxSessions()).thenReturn(5);
    }

    private SysUser user(String rawPassword) {
        SysUser user = new SysUser();
        user.setId(10001L);
        user.setAccount("20210001");
        user.setName("张三");
        user.setPassword(encoder.encode(rawPassword));
        user.setRoleCode("STUDENT");
        user.setScopeType("SELF");
        user.setStatus(1);
        user.setIsDeleted(0);
        return user;
    }

    @Test
    @DisplayName("锁定状态下直接返回 20004，不查库")
    void lockedAccountRejected() {
        when(attemptGuard.isLocked("20210001")).thenReturn(true);
        when(attemptGuard.remainingLockSeconds("20210001")).thenReturn(600L);

        assertThatThrownBy(() -> authService.login(req("20210001", "abc12345"), "127.0.0.1", "UA"))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_LOCKED));
        verify(userMapper, never()).selectOne(any());
    }

    @Test
    @DisplayName("账号不存在与密码错误返回同一错误码 20006（防枚举）")
    void badCredentialsUniform() {
        when(userMapper.selectOne(any())).thenReturn(null);
        assertThatThrownBy(() -> authService.login(req("20219999", "abc12345"), "ip", "ua"))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.BAD_CREDENTIALS));

        when(userMapper.selectOne(any())).thenReturn(user("correct123"));
        when(attemptGuard.recordFailure(anyString())).thenReturn(1L);
        assertThatThrownBy(() -> authService.login(req("20210001", "wrong123"), "ip", "ua"))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.BAD_CREDENTIALS));
    }

    @Test
    @DisplayName("第 5 次失败触发锁定 20004（ADR-15）")
    void fifthFailureLocks() {
        when(userMapper.selectOne(any())).thenReturn(user("correct123"));
        when(attemptGuard.recordFailure(anyString())).thenReturn(5L);

        assertThatThrownBy(() -> authService.login(req("20210001", "wrong123"), "ip", "ua"))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_LOCKED));
    }

    @Test
    @DisplayName("密码错误不签发令牌、不清除失败计数")
    void noTokenOnFailure() {
        when(userMapper.selectOne(any())).thenReturn(user("correct123"));
        when(attemptGuard.recordFailure(anyString())).thenReturn(2L);
        assertThatThrownBy(() -> authService.login(req("20210001", "wrong123"), "ip", "ua"))
                .isInstanceOf(BizException.class);
        verify(tokenStore, never()).registerAccess(anyString(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("登录成功：清空失败计数、登记 jti、返回 7200s 有效期与 SELF 数据范围")
    void loginSuccess() {
        SysUser stored = user("Campus@2026");
        when(userMapper.selectOne(any())).thenReturn(stored);
        when(userRoleMapper.selectRolesByUserId(anyLong())).thenReturn(List.of("STUDENT"));
        when(permissionMapper.selectCodesByRole("STUDENT"))
                .thenReturn(List.of("user:profile:read", "user:portrait:self"));

        var response = authService.login(req("20210001", "Campus@2026"), "127.0.0.1", "UA");

        assertThat(response.getToken()).isNotBlank();
        assertThat(response.getRefreshToken()).isNotBlank();
        assertThat(response.getTokenType()).isEqualTo("Bearer");
        assertThat(response.getExpiresIn()).isEqualTo(7200L);
        assertThat(response.getUser().getUserId()).isEqualTo(10001L);
        assertThat(response.getUser().getScope()).isEqualTo("SELF");
        assertThat(response.getUser().getRoles()).containsExactly("STUDENT");

        verify(attemptGuard).clear("20210001");
        verify(tokenStore).registerAccess(anyString(), eq(10001L), eq(7200L));
        verify(tokenStore).registerRefresh(anyString(), eq(10001L), eq(604800L));
        verify(userMapper).updateById(any(SysUser.class));
    }

    @Test
    @DisplayName("登录成功签发的 accessToken 可被网关同一密钥解析出身份与权限点")
    void issuedTokenCarriesScopeAndPermissions() {
        SysUser stored = user("Campus@2026");
        when(userMapper.selectOne(any())).thenReturn(stored);
        when(userRoleMapper.selectRolesByUserId(anyLong())).thenReturn(List.of("ADMIN"));
        when(permissionMapper.selectCodesByRole("ADMIN")).thenReturn(List.of("auth:user:list"));

        var response = authService.login(req("20210001", "Campus@2026"), "ip", "ua");
        var principal = jwt.toPrincipal(jwt.parse(response.getToken()));

        assertThat(principal.getUserId()).isEqualTo(10001L);
        assertThat(principal.hasRole("ADMIN")).isTrue();
        assertThat(principal.hasPermission("auth:user:list")).isTrue();
    }

    @Test
    @DisplayName("禁用账号返回 20005，且不登记令牌")
    void disabledAccountRejected() {
        SysUser stored = user("Campus@2026");
        stored.setStatus(0);
        when(userMapper.selectOne(any())).thenReturn(stored);

        assertThatThrownBy(() -> authService.login(req("20210001", "Campus@2026"), "ip", "ua"))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_DISABLED));
        verify(tokenStore, never()).registerAccess(anyString(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("登出把 jti 写入黑名单")
    void logoutBlacklists() {
        authService.logout(10001L, "jti-abc", 3600);
        verify(tokenStore).blacklist("jti-abc", 3600);
    }

    @Test
    @DisplayName("刷新令牌重放：一次性消费失败即整条会话下线")
    void refreshReplayKicksSession() {
        SysUser stored = user("Campus@2026");
        var refresh = jwt.createRefreshToken(new com.campus.common.auth.UserPrincipal(
                stored.getId(), stored.getAccount(), stored.getStudentId(), stored.getName(),
                List.of("STUDENT"), java.util.List.of(), com.campus.common.auth.DataScope.SELF));
        when(tokenStore.consumeRefresh(anyString())).thenReturn(false);
        // 令牌确实属于一台在用设备：这才构成"重放"，才该整账号下线
        when(deviceManager.deviceIdOfRefresh(anyString())).thenReturn("device-aaaa1111");

        assertThatThrownBy(() -> authService.refresh(refresh))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.TOKEN_REVOKED));
        verify(tokenStore).kickAll(eq(10001L), anyLong());

        // 正常路径：消费成功 → 重新签发
        when(tokenStore.consumeRefresh(anyString())).thenReturn(true);
        when(userMapper.selectById(10001L)).thenReturn(stored);
        when(userRoleMapper.selectRolesByUserId(10001L)).thenReturn(List.of("STUDENT"));
        when(permissionMapper.selectCodesByRole("STUDENT")).thenReturn(List.of());
        var refreshed = authService.refresh(refresh);
        assertThat(refreshed.getToken()).isNotBlank();
        ArgumentCaptor<String> jti = ArgumentCaptor.forClass(String.class);
        // 重放分支已抛异常，未签发新令牌；只有正常路径登记 1 次
        verify(tokenStore, times(1)).registerAccess(jti.capture(), eq(10001L), eq(7200L));
    }

    // ------------------------------------------------------------------ A-03 三态

    private static com.campus.auth.dto.RegisterRequest reg(String account, String role, Long studentId) {
        com.campus.auth.dto.RegisterRequest request = new com.campus.auth.dto.RegisterRequest();
        request.setAccount(account);
        request.setPassword("Campus@2026");
        request.setName("测试用户");
        request.setRoleCode(role);
        request.setStudentId(studentId);
        return request;
    }

    @Test
    @DisplayName("A-03 学生态：管理员登记学号后，令牌里带 studentId 且与 account 无关")
    void adminRegistersStudentWithStudentId() {
        when(userMapper.selectCount(any())).thenReturn(0L);
        when(userMapper.insert(any(SysUser.class))).thenAnswer(inv -> {
            SysUser u = inv.getArgument(0);
            u.setId(42L);
            return 1;
        });

        // account=zhangsan 不是学号，学号单独登记
        authService.register(reg("zhangsan", "STUDENT", 20210001L), true);

        ArgumentCaptor<SysUser> saved = ArgumentCaptor.forClass(SysUser.class);
        verify(userMapper).insert(saved.capture());
        assertThat(saved.getValue().getStudentId()).isEqualTo(20210001L);
        assertThat(saved.getValue().getAccount()).isEqualTo("zhangsan");

        // 登录签发的令牌必须带同一个学号
        SysUser stored = saved.getValue();
        when(userMapper.selectOne(any())).thenReturn(stored);
        when(userRoleMapper.selectRolesByUserId(anyLong())).thenReturn(List.of("STUDENT"));
        when(permissionMapper.selectCodesByRole("STUDENT")).thenReturn(List.of());
        var response = authService.login(req("zhangsan", "Campus@2026"), "ip", "ua");

        assertThat(response.getUser().getStudentId()).isEqualTo(20210001L);
        var principal = jwt.toPrincipal(jwt.parse(response.getToken()));
        assertThat(principal.getStudentId()).isEqualTo(20210001L);
    }

    @Test
    @DisplayName("A-03 学生态：自助注册不带学号，令牌里没有 studentId，下游按 40002 处理")
    void selfRegisterHasNoStudentId() {
        when(userMapper.selectCount(any())).thenReturn(0L);
        when(userMapper.insert(any(SysUser.class))).thenAnswer(inv -> {
            SysUser u = inv.getArgument(0);
            u.setId(7L);
            return 1;
        });

        authService.register(reg("20210009", "STUDENT", null), false);

        SysUser stored = new SysUser();
        stored.setId(7L);
        stored.setAccount("20210009");
        stored.setName("测试用户");
        stored.setRoleCode("STUDENT");
        stored.setScopeType("SELF");
        stored.setStatus(1);
        stored.setIsDeleted(0);
        stored.setPassword(encoder.encode("Campus@2026"));
        when(userMapper.selectOne(any())).thenReturn(stored);
        when(userRoleMapper.selectRolesByUserId(anyLong())).thenReturn(List.of("STUDENT"));
        when(permissionMapper.selectCodesByRole("STUDENT")).thenReturn(List.of());

        var response = authService.login(req("20210009", "Campus@2026"), "ip", "ua");
        assertThat(response.getUser().getStudentId()).isNull();
        assertThat(jwt.toPrincipal(jwt.parse(response.getToken())).getStudentId()).isNull();
    }

    @Test
    @DisplayName("A-03 越权：自助注册自带学号 → 30001（否则能拿别人学号看别人画像）")
    void selfRegisterCannotBindStudentId() {
        assertThatThrownBy(() -> authService.register(reg("someone", "STUDENT", 20210001L), false))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.ROLE_FORBIDDEN));
        verify(userMapper, never()).insert(any(SysUser.class));
    }

    @Test
    @DisplayName("A-03 同一学号不能绑两个账号 → 40001")
    void duplicateStudentIdRejected() {
        when(userMapper.selectCount(any())).thenReturn(0L, 1L);
        assertThatThrownBy(() -> authService.register(reg("another", "STUDENT", 20210001L), true))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_EXISTS));
        verify(userMapper, never()).insert(any(SysUser.class));
    }

    @Test
    @DisplayName("A-03 教师态：管理员创建教师账号，即使传学号也不接受")
    void teacherCannotHaveStudentId() {
        assertThatThrownBy(() -> authService.register(reg("t1001", "TEACHER", 20210001L), true))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
    }

    @Test
    @DisplayName("A-03 管理员态：无学号，令牌 studentId 为空")
    void adminHasNoStudentId() {
        SysUser admin = user("Campus@2026");
        admin.setAccount("admin");
        admin.setRoleCode("ADMIN");
        admin.setScopeType("ALL");
        admin.setStudentId(null);
        when(userMapper.selectOne(any())).thenReturn(admin);
        when(userRoleMapper.selectRolesByUserId(anyLong())).thenReturn(List.of("ADMIN"));
        when(permissionMapper.selectCodesByRole("ADMIN")).thenReturn(List.of());

        var response = authService.login(req("admin", "Campus@2026"), "ip", "ua");
        assertThat(response.getUser().getStudentId()).isNull();
        assertThat(jwt.toPrincipal(jwt.parse(response.getToken())).getStudentId()).isNull();
    }

    private static LoginRequest req(String account, String password) {
        LoginRequest request = new LoginRequest();
        request.setAccount(account);
        request.setPassword(password);
        return request;
    }
}
