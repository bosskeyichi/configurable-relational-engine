package com.campus.auth.dto;

import java.util.List;

/**
 * 本人权限出参（API 契约 §1.5）。
 */
public class PermissionResponse {

    public static class Menu {
        private String code;
        private String name;
        private boolean allowed;

        public Menu() {
        }

        public Menu(String code, String name, boolean allowed) {
            this.code = code;
            this.name = name;
            this.allowed = allowed;
        }

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public boolean isAllowed() {
            return allowed;
        }

        public void setAllowed(boolean allowed) {
            this.allowed = allowed;
        }
    }

    private long userId;
    private List<String> roles;
    private String scope;
    private List<String> permissions;
    private List<Menu> menus;

    public long getUserId() {
        return userId;
    }

    public void setUserId(long userId) {
        this.userId = userId;
    }

    public List<String> getRoles() {
        return roles;
    }

    public void setRoles(List<String> roles) {
        this.roles = roles;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public List<String> getPermissions() {
        return permissions;
    }

    public void setPermissions(List<String> permissions) {
        this.permissions = permissions;
    }

    public List<Menu> getMenus() {
        return menus;
    }

    public void setMenus(List<Menu> menus) {
        this.menus = menus;
    }
}
