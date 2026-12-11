package com.campus.auth.dto;

import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 角色权限配置入参（API 契约 §1.9）。
 */
public class RolePermissionRequest {

    @NotNull(message = "permissionCodes 不能为空")
    private List<String> permissionCodes;

    /** 乐观锁版本（数据库设计 §2.2 未建版本列时可为空，非空则校验）。 */
    private Integer version;

    public List<String> getPermissionCodes() {
        return permissionCodes;
    }

    public void setPermissionCodes(List<String> permissionCodes) {
        this.permissionCodes = permissionCodes;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }
}
