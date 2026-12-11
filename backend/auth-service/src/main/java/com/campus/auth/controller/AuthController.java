package com.campus.auth.controller;

import com.campus.auth.dto.DeviceInfoVO;
import com.campus.auth.dto.LoginRequest;
import com.campus.auth.dto.PermissionResponse;
import com.campus.auth.dto.RefreshRequest;
import com.campus.auth.dto.RegisterRequest;
import com.campus.auth.dto.TokenResponse;
import com.campus.auth.service.AuthService;
import com.campus.common.api.ErrorCode;
import com.campus.common.api.R;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.exception.BizException;
import com.campus.common.jwt.JwtTokenProvider;
import com.campus.common.web.UserContext;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 认证接口（API 契约 §1.1–§1.5）。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final JwtTokenProvider jwtTokenProvider;

    public AuthController(AuthService authService, JwtTokenProvider jwtTokenProvider) {
        this.authService = authService;
        this.jwtTokenProvider = jwtTokenProvider;
    }

    /** §1.1 注册（匿名）。 */
    @PostMapping("/register")
    public R<Map<String, Object>> register(@Valid @RequestBody RegisterRequest request) {
        UserPrincipal principal = UserContext.get();
        boolean isAdmin = principal != null && principal.hasRole("ADMIN");
        return R.ok(authService.register(request, isAdmin));
    }

    /** §1.2 登录（匿名）。 */
    @PostMapping("/login")
    public R<TokenResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        String ip = clientIp(httpRequest);
        String ua = httpRequest.getHeader("User-Agent");
        return R.ok(authService.login(request, ip, ua,
                request.getDeviceId(), request.getDeviceName(), request.getPlatform()));
    }

    /** §1.3 刷新令牌（匿名，需 refreshToken）。 */
    @PostMapping("/refresh")
    public R<TokenResponse> refresh(@Valid @RequestBody RefreshRequest request, HttpServletRequest httpRequest) {
        return R.ok(authService.refresh(request.getRefreshToken(),
                clientIp(httpRequest), httpRequest.getHeader("User-Agent")));
    }

    /** §1.4 登出（已登录）。 */
    @PostMapping("/logout")
    public R<Void> logout(HttpServletRequest request) {
        UserPrincipal principal = UserContext.require();
        String token = request.getHeader("Authorization");
        if (token == null || !token.startsWith("Bearer ")) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        Claims claims = jwtTokenProvider.parseQuietly(token.substring(7));
        if (claims == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        long remaining = Math.max(1, (claims.getExpiration().getTime() - System.currentTimeMillis()) / 1000);
        authService.logout(principal.getUserId(), claims.getId(), remaining);
        return R.ok();
    }

    /**
     * §1.10 本人设备列表（已登录）。
     *
     * <p>只列本人设备：设备标识与元信息属于会话数据，管理员要看别人的设备应当走管理接口并留审计，
     * 而不是复用这个自助接口。
     */
    @GetMapping("/devices")
    @PreAuthorize("isAuthenticated()")
    public R<Map<String, Object>> devices() {
        UserPrincipal principal = UserContext.require();
        List<DeviceInfoVO> items = authService.listDevices(principal.getUserId());
        Map<String, Object> data = new LinkedHashMap<>(4);
        data.put("items", items);
        data.put("total", items.size());
        data.put("maxSessions", authService.maxSessions());
        return R.ok(data);
    }

    /**
     * §1.11 按设备撤销会话（已登录）。
     *
     * <p>撤销目标状态是"这台设备不再在线"，重复撤销返回 revoked=false 而不是报错；
     * 撤销自己正在用的设备同样允许，等价于在该设备上退出登录。
     */
    @DeleteMapping("/devices/{deviceId}")
    @PreAuthorize("isAuthenticated()")
    public R<Map<String, Object>> revokeDevice(@PathVariable String deviceId) {
        UserPrincipal principal = UserContext.require();
        boolean revoked = authService.revokeDevice(principal.getUserId(), deviceId);
        Map<String, Object> data = new LinkedHashMap<>(2);
        data.put("deviceId", deviceId);
        data.put("revoked", revoked);
        return R.ok(data);
    }

    /** §1.5 查询本人权限。 */
    @GetMapping("/permissions")
    @PreAuthorize("isAuthenticated()")
    public R<PermissionResponse> permissions() {
        return R.ok(authService.permissions(UserContext.require()));
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
