package com.campus.auth.entity;

import com.baomidou.mybatisplus.annotation.TableName;

/**
 * 用户-角色关联（数据库设计 §2.4）。
 */
@TableName("sys_user_role")
public class SysUserRole {

    private Long userId;
    private String roleCode;

    public SysUserRole() {
    }

    public SysUserRole(Long userId, String roleCode) {
        this.userId = userId;
        this.roleCode = roleCode;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getRoleCode() {
        return roleCode;
    }

    public void setRoleCode(String roleCode) {
        this.roleCode = roleCode;
    }
}
