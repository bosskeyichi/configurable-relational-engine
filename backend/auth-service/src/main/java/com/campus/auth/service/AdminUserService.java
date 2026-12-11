package com.campus.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.campus.auth.dto.AdminUserItem;
import com.campus.auth.dto.RolePermissionRequest;
import com.campus.auth.entity.SysPermission;
import com.campus.auth.entity.SysRolePermission;
import com.campus.auth.entity.SysUser;
import com.campus.auth.mapper.SysPermissionMapper;
import com.campus.auth.mapper.SysRolePermissionMapper;
import com.campus.auth.mapper.SysUserMapper;
import com.campus.auth.security.DeviceSessionStore;
import com.campus.auth.security.TokenStore;
import com.campus.auth.support.RoleCodes;
import com.campus.common.api.ErrorCode;
import com.campus.common.api.PageResult;
import com.campus.common.constant.RedisKeys;
import com.campus.common.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 管理员用例：用户分页、禁用/启用、强制下线、角色权限配置（契约 §1.6~§1.9）。
 */
@Service
public class AdminUserService {

    private static final Logger log = LoggerFactory.getLogger(AdminUserService.class);

    private final SysUserMapper userMapper;
    private final SysPermissionMapper permissionMapper;
    private final SysRolePermissionMapper rolePermissionMapper;
    private final TokenStore tokenStore;
    private final DeviceSessionStore deviceSessionStore;
    private final StringRedisTemplate redisTemplate;

    public AdminUserService(SysUserMapper userMapper, SysPermissionMapper permissionMapper,
                            SysRolePermissionMapper rolePermissionMapper, TokenStore tokenStore,
                            DeviceSessionStore deviceSessionStore, StringRedisTemplate redisTemplate) {
        this.userMapper = userMapper;
        this.permissionMapper = permissionMapper;
        this.rolePermissionMapper = rolePermissionMapper;
        this.tokenStore = tokenStore;
        this.deviceSessionStore = deviceSessionStore;
        this.redisTemplate = redisTemplate;
    }

    /** 用户分页（契约 §1.6）。 */
    public PageResult<AdminUserItem> pageUsers(long page, long size, String keyword, String roleCode,
                                               Integer status, Long deptId) {
        LambdaQueryWrapper<SysUser> wrapper = Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getIsDeleted, 0)
                .eq(roleCode != null && !roleCode.isBlank(), SysUser::getRoleCode,
                        roleCode == null ? null : roleCode.toUpperCase(java.util.Locale.ROOT))
                .eq(status != null, SysUser::getStatus, status)
                .and(keyword != null && !keyword.isBlank(), w -> w
                        .like(SysUser::getAccount, keyword)
                        .or().like(SysUser::getName, keyword))
                .orderByDesc(SysUser::getCreatedAt);
        IPage<SysUser> result = userMapper.selectPage(Page.of(page, size), wrapper);
        List<AdminUserItem> items = result.getRecords().stream().map(AdminUserService::toItem).toList();
        return PageResult.of(items, result.getTotal(), page, size);
    }

    /** 禁用/启用（契约 §1.7）：禁用时遍历该用户 jti 写黑名单，强制下线。 */
    @Transactional
    public void updateStatus(long userId, int status) {
        SysUser user = requireUser(userId);
        SysUser update = new SysUser();
        update.setId(user.getId());
        update.setStatus(status);
        userMapper.updateById(update);
        if (status == 0) {
            int kicked = tokenStore.kickAll(userId, 7200L);
            // 设备记录一并清掉：账号已禁用，设备列表里还留着"在线"条目会误导管理员，
            // 也让该账号下次启用后看到一批不属于当前会话的历史设备
            int cleared = deviceSessionStore.clearAll(userId);
            log.info("禁用账号并强制下线 userId={} kicked={} devicesCleared={}", userId, kicked, cleared);
        }
    }

    /** 强制下线（契约 §1.8）。 */
    public int forceLogout(long userId) {
        requireUser(userId);
        int kicked = tokenStore.kickAll(userId, 7200L);
        deviceSessionStore.clearAll(userId);
        return kicked;
    }

    /** 角色权限配置（契约 §1.9）：改完刷新 Redis 权限缓存。 */
    @Transactional
    public void updateRolePermissions(String roleCode, RolePermissionRequest request) {
        String role = roleCode == null ? "" : roleCode.toUpperCase(java.util.Locale.ROOT);
        if (!RoleCodes.isValid(role)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "角色编码非法: " + roleCode);
        }
        List<Long> ids = request.getPermissionCodes().stream()
                .distinct()
                .map(code -> {
                    Long id = permissionMapper.selectIdByCode(code);
                    if (id == null) {
                        throw new BizException(ErrorCode.PARAM_INVALID, "权限点不存在: " + code);
                    }
                    return id;
                })
                .toList();
        rolePermissionMapper.deleteByRole(role);
        ids.forEach(id -> rolePermissionMapper.insert(new SysRolePermission(role, id)));
        redisTemplate.delete(RedisKeys.rolePermissions(role));
        log.info("角色权限已更新 role={} count={}", role, ids.size());
    }

    /** 权限点全量清单（前端角色配置页依赖）。 */
    public List<SysPermission> listPermissions() {
        return permissionMapper.selectList(Wrappers.<SysPermission>lambdaQuery().orderByAsc(SysPermission::getCode));
    }

    private SysUser requireUser(long userId) {
        SysUser user = userMapper.selectById(userId);
        if (user == null || (user.getIsDeleted() != null && user.getIsDeleted() == 1)) {
            throw new BizException(ErrorCode.STUDENT_NOT_FOUND, "用户不存在");
        }
        return user;
    }

    private static AdminUserItem toItem(SysUser user) {
        AdminUserItem item = new AdminUserItem();
        item.setUserId(user.getId());
        item.setAccount(user.getAccount());
        item.setStudentId(user.getStudentId());
        item.setName(user.getName());
        item.setRoleCode(user.getRoleCode());
        item.setScopeType(user.getScopeType());
        item.setScopeValue(user.getScopeValue());
        item.setStatus(user.getStatus());
        item.setLastLoginAt(user.getLastLoginAt());
        item.setCreatedAt(user.getCreatedAt());
        return item;
    }
}
