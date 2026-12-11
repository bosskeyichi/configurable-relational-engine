package com.campus.auth.controller;

import com.campus.auth.dto.AdminUserItem;
import com.campus.auth.dto.RolePermissionRequest;
import com.campus.auth.dto.UserStatusRequest;
import com.campus.auth.entity.SysPermission;
import com.campus.auth.service.AdminUserService;
import com.campus.auth.service.AuthService;
import com.campus.common.api.PageQuery;
import com.campus.common.api.PageResult;
import com.campus.common.api.R;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 管理员接口（API 契约 §1.6–§1.9）。权限点级校验由 {@code @PreAuthorize} 完成（L2）。
 */
@RestController
@RequestMapping("/api/admin")
public class AdminUserController {

    private final AdminUserService adminUserService;
    private final AuthService authService;

    public AdminUserController(AdminUserService adminUserService, AuthService authService) {
        this.adminUserService = adminUserService;
        this.authService = authService;
    }

    /** §1.6 用户分页。 */
    @GetMapping("/users")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('auth:user:list')")
    public R<PageResult<AdminUserItem>> users(@RequestParam(required = false) Integer page,
                                              @RequestParam(required = false) Integer size,
                                              @RequestParam(required = false) String keyword,
                                              @RequestParam(required = false) String roleCode,
                                              @RequestParam(required = false) Integer status,
                                              @RequestParam(required = false) Long deptId) {
        long p = PageQuery.checkPage(page);
        long s = PageQuery.checkSize(size);
        return R.ok(adminUserService.pageUsers(p, s, keyword, roleCode, status, deptId));
    }

    /** §1.7 禁用/启用。 */
    @PutMapping("/users/{userId}/status")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('auth:user:status')")
    public R<Void> updateStatus(@PathVariable long userId, @Valid @RequestBody UserStatusRequest request) {
        adminUserService.updateStatus(userId, request.getStatus());
        return R.ok();
    }

    /** §1.8 强制下线。 */
    @PostMapping("/users/{userId}/force-logout")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('auth:user:logout')")
    public R<Map<String, Object>> forceLogout(@PathVariable long userId) {
        int kicked = adminUserService.forceLogout(userId);
        return R.ok(Map.of("kickedSessions", kicked));
    }

    /** §1.9 角色权限配置。 */
    @PutMapping("/roles/{roleCode}/permissions")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('auth:role:update')")
    public R<Void> updateRolePermissions(@PathVariable String roleCode,
                                         @Valid @RequestBody RolePermissionRequest request) {
        adminUserService.updateRolePermissions(roleCode, request);
        return R.ok();
    }

    /** 权限点清单（前端角色配置页）。 */
    @GetMapping("/permissions")
    @PreAuthorize("hasRole('ADMIN')")
    public R<List<SysPermission>> permissions() {
        return R.ok(adminUserService.listPermissions());
    }
}
