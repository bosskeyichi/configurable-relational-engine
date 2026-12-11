package com.campus.auth.dto;

import java.util.List;

/**
 * 登录/刷新出参（API 契约 §1.2，字段名不可改）。
 */
public class TokenResponse {

    public static class UserBrief {
        private long userId;
        private String account;
        /** 学号；未绑定学号的账号为 null（字段名与契约 §1.2 一致）。 */
        private Long studentId;
        private String name;
        private List<String> roles;
        private String scope;
        private String avatarUrl;

        public long getUserId() {
            return userId;
        }

        public void setUserId(long userId) {
            this.userId = userId;
        }

        public String getAccount() {
            return account;
        }

        public void setAccount(String account) {
            this.account = account;
        }

        public Long getStudentId() {
            return studentId;
        }

        public void setStudentId(Long studentId) {
            this.studentId = studentId;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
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

        public String getAvatarUrl() {
            return avatarUrl;
        }

        public void setAvatarUrl(String avatarUrl) {
            this.avatarUrl = avatarUrl;
        }
    }

    private String token;
    private String refreshToken;
    private String tokenType = "Bearer";
    private long expiresIn;
    private UserBrief user;
    /** 本次登录落到的设备标识。客户端需要持久化它，下次登录带回来才算同一台设备。 */
    private String deviceId;
    /** 该账号允许同时在线的最多设备数（campus.auth.device.max-sessions），0 表示不限制。 */
    private int deviceSessionLimit;

    /**
     * 单会话模式是否开启（第十六轮 t53）。
     *
     * <p>出参如实反映当前生效语义：开启时前端应当提示「在其它设备登录会顶掉这台」，
     * 而不是拿 deviceSessionLimit 去猜——上限为 1 也可能是配置成 1 的并存模式。
     */
    private boolean singleSession;

    /**
     * 这个账号所属的业务场景（campus / enterprise / hospital）；管理员为 null。
     *
     * <p>为什么放在登录响应而不是让前端按角色推：三个场景的普通用户共用 STUDENT 角色码，
     * 按角色推只能得到「都是校园」，企业员工登录后会被带到学生的画像页。
     * 前端拿到它就去刷新场景声明，不必再猜。
     */
    private String sceneId;

    public String getSceneId() {
        return sceneId;
    }

    public void setSceneId(String sceneId) {
        this.sceneId = sceneId;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public String getRefreshToken() {
        return refreshToken;
    }

    public void setRefreshToken(String refreshToken) {
        this.refreshToken = refreshToken;
    }

    public String getTokenType() {
        return tokenType;
    }

    public void setTokenType(String tokenType) {
        this.tokenType = tokenType;
    }

    public long getExpiresIn() {
        return expiresIn;
    }

    public void setExpiresIn(long expiresIn) {
        this.expiresIn = expiresIn;
    }

    public UserBrief getUser() {
        return user;
    }

    public void setUser(UserBrief user) {
        this.user = user;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public void setDeviceId(String deviceId) {
        this.deviceId = deviceId;
    }

    public int getDeviceSessionLimit() {
        return deviceSessionLimit;
    }

    public void setDeviceSessionLimit(int deviceSessionLimit) {
        this.deviceSessionLimit = deviceSessionLimit;
    }

    public boolean isSingleSession() {
        return singleSession;
    }

    public void setSingleSession(boolean singleSession) {
        this.singleSession = singleSession;
    }
}
