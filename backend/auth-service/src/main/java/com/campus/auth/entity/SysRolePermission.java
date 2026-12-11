package com.campus.auth.entity;

import com.baomidou.mybatisplus.annotation.TableName;

/**
 * 角色-权限点关联（数据库设计 §2.4）。
 */
@TableName("sys_role_permission")
public class SysRolePermission {

    private String roleCode;
    private Long permissionId;

    public SysRolePermission() {
    }

    public SysRolePermission(String roleCode, Long permissionId) {
        this.roleCode = roleCode;
        this.permissionId = permissionId;
    }

    public String getRoleCode() {
        return roleCode;
    }

    public void setRoleCode(String roleCode) {
        this.roleCode = roleCode;
    }

    public Long getPermissionId() {
        return permissionId;
    }

    public void setPermissionId(Long permissionId) {
        this.permissionId = permissionId;
    }
}
