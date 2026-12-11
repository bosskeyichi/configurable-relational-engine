package com.campus.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.auth.dto.LoginRequest;
import com.campus.auth.dto.PermissionResponse;
import com.campus.auth.dto.RegisterRequest;
import com.campus.auth.dto.TokenResponse;
import com.campus.auth.entity.LoginLog;
import com.campus.auth.entity.SysUser;
import com.campus.auth.mapper.LoginLogMapper;
import com.campus.auth.mapper.SysPermissionMapper;
import com.campus.auth.mapper.SysUserMapper;
import com.campus.auth.mapper.SysUserRoleMapper;
import com.campus.auth.dto.DeviceInfoVO;
import com.campus.auth.security.DeviceManager;
import com.campus.auth.security.DeviceSession;
import com.campus.auth.security.LoginAttemptGuard;
import com.campus.auth.security.TokenStore;
import com.campus.auth.support.RoleCodes;
import com.campus.common.api.ErrorCode;
import com.campus.common.auth.DataScope;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.constant.KafkaTopics;
import com.campus.common.context.TraceContext;
import com.campus.common.exception.BizException;
import com.campus.common.jwt.JwtTokenProvider;
import io.jsonwebtoken.Claims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 认证核心：注册、登录（含锁定与黑名单）、刷新、登出、强制下线、权限查询。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final SysUserMapper userMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final SysPermissionMapper permissionMapper;
    private final LoginLogMapper loginLogMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final LoginAttemptGuard attemptGuard;
    private final TokenStore tokenStore;
    private final DeviceManager deviceManager;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    public AuthService(SysUserMapper userMapper, SysUserRoleMapper userRoleMapper,
                       SysPermissionMapper permissionMapper, LoginLogMapper loginLogMapper,
                       PasswordEncoder passwordEncoder, JwtTokenProvider jwtTokenProvider,
                       LoginAttemptGuard attemptGuard, TokenStore tokenStore,
                       DeviceManager deviceManager,
                       KafkaTemplate<String, Object> kafkaTemplate) {
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.permissionMapper = permissionMapper;
        this.loginLogMapper = loginLogMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.attemptGuard = attemptGuard;
        this.tokenStore = tokenStore;
        this.deviceManager = deviceManager;
        this.kafkaTemplate = kafkaTemplate;
    }

    // ------------------------------------------------------------------ 注册

    /**
     * 注册（契约 §1.1）。学生自助注册只允许 STUDENT，其他角色仅管理员创建。
     */
    @Transactional
    public Map<String, Object> register(RegisterRequest req, boolean isAdmin) {
        String role = req.getRoleCode().toUpperCase(java.util.Locale.ROOT);
        if (!RoleCodes.isValid(role)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "roleCode 非法");
        }
        if (!RoleCodes.STUDENT.equals(role) && !isAdmin) {
            throw new BizException(ErrorCode.ROLE_FORBIDDEN, "高权限角色仅管理员可创建");
        }
        Long studentId = req.getStudentId();
        if (studentId != null) {
            // 学号决定 SELF 数据范围指向谁，只能由管理员登记：自助注册若能自带学号，
            // 随便填一个别人的学号注册就能看到那个学生的画像。
            if (!isAdmin) {
                throw new BizException(ErrorCode.ROLE_FORBIDDEN, "学号只能由管理员登记");
            }
            if (!RoleCodes.STUDENT.equals(role)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "只有学生账号可以绑定学号");
            }
        }
        Long exists = userMapper.selectCount(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getAccount, req.getAccount()));
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.ACCOUNT_EXISTS);
        }
        if (studentId != null) {
            Long bound = userMapper.selectCount(Wrappers.<SysUser>lambdaQuery()
                    .eq(SysUser::getStudentId, studentId)
                    .eq(SysUser::getIsDeleted, 0));
            if (bound != null && bound > 0) {
                // 同一学号绑到两个账号，等于两个登录名共享一份画像与数据范围
                throw new BizException(ErrorCode.ACCOUNT_EXISTS, "该学号已绑定其他账号");
            }
        }
        SysUser user = new SysUser();
        user.setAccount(req.getAccount());
        user.setStudentId(studentId);
        user.setPassword(passwordEncoder.encode(req.getPassword()));
        user.setName(req.getName());
        user.setRoleCode(role);
        user.setScopeType(RoleCodes.defaultScopeType(role));
        user.setScopeValue(null);
        user.setStatus(1);
        user.setIsDeleted(0);
        userMapper.insert(user);
        userRoleMapper.insert(new com.campus.auth.entity.SysUserRole(user.getId(), role));

        publishNotice(user, "欢迎加入个人关系智能引擎");
        log.info("注册成功 account={} role={} userId={}", user.getAccount(), role, user.getId());

        Map<String, Object> data = new HashMap<>(4);
        data.put("userId", user.getId());
        data.put("account", user.getAccount());
        data.put("studentId", user.getStudentId());
        return data;
    }

    // ------------------------------------------------------------------ 登录

    /**
     * 登录（契约 §1.2）：锁定检查 → 查用户 → BCrypt 校验 → 组 claim → 签发 → 写日志。
     *
     * <p>失败统一返回 20006（不区分账号是否存在，防枚举）。
     */
    @Transactional
    public TokenResponse login(LoginRequest req, String ip, String ua) {
        return login(req, ip, ua, req.getDeviceId(), req.getDeviceName(), req.getPlatform());
    }

    /**
     * 登录并登记设备会话。
     *
     * <p>设备信息是可选入参：老客户端不传也能登录，服务端从 User-Agent 推出设备名与平台，
     * deviceId 由服务端生成。强制要求客户端上报会让所有既有调用方在升级前登录失败。
     */
    @Transactional
    public TokenResponse login(LoginRequest req, String ip, String ua,
                               String deviceId, String deviceName, String platform) {
        String account = req.getAccount();
        if (attemptGuard.isLocked(account)) {
            recordLoginLog(account, false, ip, ua, "ACCOUNT_LOCKED");
            long remaining = attemptGuard.remainingLockSeconds(account);
            throw new BizException(ErrorCode.ACCOUNT_LOCKED,
                    "账号已锁定，请 " + Math.max(1, remaining / 60) + " 分钟后重试");
        }
        SysUser user = userMapper.selectOne(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getAccount, account)
                .eq(SysUser::getIsDeleted, 0)
                .last("LIMIT 1"));
        if (user == null) {
            attemptGuard.recordFailure(account);
            recordLoginLog(account, false, ip, ua, "BAD_CREDENTIALS");
            throw new BizException(ErrorCode.BAD_CREDENTIALS);
        }
        if (!user.isEnabled()) {
            recordLoginLog(account, false, ip, ua, "ACCOUNT_DISABLED");
            throw new BizException(ErrorCode.ACCOUNT_DISABLED);
        }
        if (!passwordEncoder.matches(req.getPassword(), user.getPassword())) {
            long failures = attemptGuard.recordFailure(account);
            recordLoginLog(account, false, ip, ua, "BAD_CREDENTIALS");
            if (failures >= LoginAttemptGuard.MAX_FAILURES) {
                throw new BizException(ErrorCode.ACCOUNT_LOCKED, "连续失败 5 次，账号锁定 15 分钟");
            }
            throw new BizException(ErrorCode.BAD_CREDENTIALS);
        }

        attemptGuard.clear(account);
        Issued issued = issueTokens(user);
        TokenResponse response = issued.response();
        // 设备登记放在签发之后：deviceId 与两个 jti 都要先有值，登记才有内容可写
        DeviceSession session = deviceManager.register(user.getId(), deviceId, deviceName, platform,
                ip, ua, issued.accessJti(), issued.refreshJti()).session();
        response.setDeviceId(session.deviceId());
        response.setDeviceSessionLimit(deviceManager.getMaxSessions());
        // 单会话开启时上限恒为 1：设备列表里只会剩下刚登录的这台。
        // 出参如实反映生效值，前端不必自己推断开关状态。
        response.setSingleSession(deviceManager.isSingleSession());
        touchLastLogin(user.getId());
        recordLoginLog(account, true, ip, ua, null);
        log.info("登录成功 account={} userId={}", account, user.getId());
        return response;
    }

    // ------------------------------------------------------------------ 刷新

    /** 刷新令牌（契约 §1.3）：一次性轮换，重放判定整条会话下线。 */
    public TokenResponse refresh(String refreshToken) {
        return refresh(refreshToken, null, null);
    }

    /**
     * 刷新令牌（带客户端信息，用于更新设备活跃时间）。
     *
     * <p>三种失败必须分开：
     * <ul>
     *   <li>设备被撤销过 → 20003 且<b>不</b>整账号下线，否则踢一台设备会把同账号其它设备一起踢掉；</li>
     *   <li>令牌不属于任何登记设备（上线前签发的旧令牌）→ 按一次性消费判定，不牵连账号；</li>
     *   <li>令牌消费失败且确属某台在用设备 → 判为重放，整账号下线。</li>
     * </ul>
     */
    public TokenResponse refresh(String refreshToken, String ip, String ua) {
        Claims claims;
        try {
            claims = jwtTokenProvider.parse(refreshToken);
        } catch (io.jsonwebtoken.ExpiredJwtException e) {
            throw new BizException(ErrorCode.TOKEN_EXPIRED);
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        if (!JwtTokenProvider.TYPE_REFRESH.equals(claims.get(JwtTokenProvider.CLAIM_TYPE, String.class))) {
            throw new BizException(ErrorCode.TOKEN_REVOKED);
        }
        String jti = claims.getId();
        long userId = Long.parseLong(claims.getSubject());
        if (deviceManager.isRefreshRevoked(jti)) {
            // 这台设备是被主动撤销的，不是令牌被偷：只拒这一次，不动同账号其它设备
            throw new BizException(ErrorCode.TOKEN_REVOKED);
        }
        String deviceId = deviceManager.deviceIdOfRefresh(jti);
        if (!tokenStore.consumeRefresh(jti)) {
            if (deviceId == null) {
                // 没有设备归属的令牌（本次上线前签发）没有"是否重放"的可比对象，
                // 按一次性语义直接拒绝即可，不必让整账号下线
                throw new BizException(ErrorCode.TOKEN_REVOKED);
            }
            // 已用过的 refreshToken 再次出现 → 判定重放，整条会话下线
            tokenStore.kickAll(userId, jwtTokenProvider.getRefreshTokenTtlSeconds());
            throw new BizException(ErrorCode.TOKEN_REVOKED);
        }
        SysUser user = userMapper.selectById(userId);
        if (user == null || !user.isEnabled()) {
            throw new BizException(ErrorCode.ACCOUNT_DISABLED);
        }
        Issued issued = issueTokens(user);
        TokenResponse response = issued.response();
        // 刷新后令牌换了一对，设备记录里的归属必须跟着换；否则撤销该设备时拉黑的是已过期的旧 jti，
        // 新签发的 access 仍能用到自然过期，撤销等于没做
        deviceManager.onRefresh(userId, deviceId, issued.accessJti(), issued.refreshJti(), ip, ua);
        response.setDeviceId(deviceId);
        response.setDeviceSessionLimit(deviceManager.getMaxSessions());
        return response;
    }

    // ------------------------------------------------------------------ 登出

    /** 登出（契约 §1.4）：当前 jti 进黑名单，TTL 至自然过期。 */
    public void logout(long userId, String jti, long remainingSeconds) {
        if (jti == null || jti.isBlank()) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        tokenStore.blacklist(jti, Math.max(1, remainingSeconds));
        deviceManager.unbindAccess(userId, jti);
        log.info("登出 userId={} jti={}", userId, jti);
    }

    /** 强制下线（契约 §1.8）。 */
    public int forceLogout(long userId) {
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.STUDENT_NOT_FOUND, "用户不存在");
        }
        int kicked = tokenStore.kickAll(userId, jwtTokenProvider.getAccessTokenTtlSeconds());
        deviceManager.clearAll(userId);
        return kicked;
    }

    // ------------------------------------------------------------------ 权限查询

    /** 本人权限（契约 §1.5：roles/scope/permissions/menus）。 */
    public PermissionResponse permissions(UserPrincipal principal) {
        List<String> roles = userRoleMapper.selectRolesByUserId(principal.getUserId());
        if (roles.isEmpty() && principal.getRoles() != null && !principal.getRoles().isEmpty()) {
            roles = principal.getRoles();
        }
        List<String> perms = roles.stream()
                .flatMap(role -> permissionMapper.selectCodesByRole(role).stream())
                .distinct()
                .sorted()
                .toList();
        PermissionResponse response = new PermissionResponse();
        response.setUserId(principal.getUserId());
        response.setRoles(roles);
        response.setScope(principal.getScope() == null ? DataScope.SELF.toScopeString()
                : principal.getScope().toScopeString());
        response.setPermissions(perms);
        response.setMenus(roles.stream().findFirst()
                .map(role -> RoleCodes.menuCodes(role).stream()
                        .map(code -> new PermissionResponse.Menu(code, menuName(code), true))
                        .toList())
                .orElse(List.of()));
        return response;
    }

    private static String menuName(String code) {
        return switch (code) {
            case "screen" -> "数据大屏";
            case "students" -> "学生画像";
            case "warnings" -> "预警管理";
            case "jobs" -> "湖仓作业";
            case "users" -> "用户管理";
            case "export" -> "报表导出";
            case "ai" -> "AI 助手";
            case "courses" -> "课程分析";
            case "profile" -> "个人资料";
            case "portrait" -> "我的画像";
            case "recommend" -> "智能推荐";
            default -> code;
        };
    }

    // ------------------------------------------------------------------ 私有

    /** 列出账号下在线设备（契约 §1.10）。 */
    public List<DeviceInfoVO> listDevices(long userId) {
        return deviceManager.list(userId);
    }

    /**
     * 按设备撤销会话（契约 §1.11）。
     *
     * @return true 表示该设备此前在线并已被撤销；false 表示账号下没有这台设备
     */
    public boolean revokeDevice(long userId, String deviceId) {
        return deviceManager.revoke(userId, deviceId);
    }

    /** 并发会话上限，0 表示不限制（campus.auth.device.max-sessions）。 */
    public int maxSessions() {
        return deviceManager.getMaxSessions();
    }

    /**
     * 签发结果：响应体 + 两个 jti。
     *
     * <p>jti 单独返回而不是让调用方再解析一遍响应里的令牌：
     * 解析要走一次签名校验，且拿不到时只能返回 null，调用方无法区分"解析失败"与"没有 jti"。
     */
    private record Issued(TokenResponse response, String accessJti, String refreshJti) {
    }

    private Issued issueTokens(SysUser user) {
        List<String> roles = userRoleMapper.selectRolesByUserId(user.getId());
        if (roles.isEmpty()) {
            roles = List.of(user.getRoleCode());
        }
        List<String> perms = roles.stream()
                .flatMap(role -> permissionMapper.selectCodesByRole(role).stream())
                .distinct()
                .toList();
        DataScope scope = DataScope.parse(scopeString(user));
        // 学号原样带进令牌：下游只认这一条路径，不再从 account 猜（A-03）
        /* 场景写进令牌：下游按「请求者所属场景」过滤数据，而不是全局当前场景。
         * 不带的话，企业账号能读到校园的课程榜（实测 1001 查到 campus 的 PageRank）。 */
        UserPrincipal principal = new UserPrincipal(user.getId(), user.getAccount(), user.getStudentId(),
                user.getName(), roles, perms, scope, user.getSceneId());

        String accessToken = jwtTokenProvider.createAccessToken(principal);
        String refreshToken = jwtTokenProvider.createRefreshToken(principal);
        Claims accessClaims = jwtTokenProvider.parse(accessToken);
        Claims refreshClaims = jwtTokenProvider.parse(refreshToken);

        tokenStore.registerAccess(accessClaims.getId(), user.getId(), jwtTokenProvider.getAccessTokenTtlSeconds());
        tokenStore.registerRefresh(refreshClaims.getId(), user.getId(), jwtTokenProvider.getRefreshTokenTtlSeconds());

        TokenResponse.UserBrief brief = new TokenResponse.UserBrief();
        brief.setUserId(user.getId());
        brief.setAccount(user.getAccount());
        brief.setStudentId(user.getStudentId());
        brief.setName(user.getName());
        brief.setRoles(roles);
        brief.setScope(scope.toScopeString());
        brief.setAvatarUrl(null);

        TokenResponse response = new TokenResponse();
        response.setToken(accessToken);
        response.setRefreshToken(refreshToken);
        response.setExpiresIn(jwtTokenProvider.getAccessTokenTtlSeconds());
        response.setUser(brief);
        /* 账号所属场景随令牌一起下发：前端拿到它就刷新场景声明并跳到该场景的首页。
         * 刷新令牌走同一条 issueTokens，所以这里设一次，登录与刷新都带上。
         * 管理员没有绑定场景（sceneId 为 null），前端据此保持当前场景不变。 */
        response.setSceneId(user.getSceneId());
        return new Issued(response, accessClaims.getId(), refreshClaims.getId());
    }

    private static String scopeString(SysUser user) {
        String type = user.getScopeType() == null ? RoleCodes.defaultScopeType(user.getRoleCode()) : user.getScopeType();
        if ("ALL".equalsIgnoreCase(type) || "SELF".equalsIgnoreCase(type)) {
            return type.toUpperCase(java.util.Locale.ROOT);
        }
        if (user.getScopeValue() == null || user.getScopeValue().isBlank()) {
            // 未绑定班级/院系时收敛到 SELF，避免越权放宽
            log.warn("用户 {} 角色 {} 未绑定 scope_value，降级为 SELF", user.getId(), user.getRoleCode());
            return "SELF";
        }
        return type.toUpperCase(java.util.Locale.ROOT) + ":" + user.getScopeValue();
    }

    private void touchLastLogin(Long userId) {
        SysUser update = new SysUser();
        update.setId(userId);
        update.setLastLoginAt(LocalDateTime.now());
        userMapper.updateById(update);
    }

    private void recordLoginLog(String account, boolean success, String ip, String ua, String failReason) {
        try {
            LoginLog log = new LoginLog();
            log.setAccount(account);
            log.setSuccess(success ? 1 : 0);
            log.setIp(ip);
            log.setUa(ua == null ? null : ua.length() > 255 ? ua.substring(0, 255) : ua);
            log.setFailReason(failReason);
            log.setCreatedAt(LocalDateTime.now());
            loginLogMapper.insert(log);
        } catch (RuntimeException e) {
            // 日志失败不影响主流程
            AuthService.log.warn("写 login_log 失败: {}", e.getMessage());
        }
    }

    private void publishNotice(SysUser user, String content) {
        try {
            Map<String, Object> event = new HashMap<>(8);
            event.put("receiverIds", List.of(user.getId()));
            event.put("msgType", "WELCOME");
            event.put("title", "欢迎");
            event.put("content", content);
            event.put("traceId", TraceContext.getTraceId());
            kafkaTemplate.send(KafkaTopics.NOTICE_SEND, String.valueOf(user.getId()), event)
                    .whenComplete((result, ex) -> {
                        if (ex != null) {
                            log.warn("发送欢迎站内信失败（不影响注册） userId={} err={}",
                                    user.getId(), ex.getMessage());
                        }
                    });
        } catch (RuntimeException e) {
            log.warn("发送欢迎站内信失败（不影响注册）: {}", e.getMessage());
        }
    }
}
