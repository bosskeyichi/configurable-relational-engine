package com.campus.common.constant;

/**
 * Redis 键规范（数据库设计 §13，冻结）。禁止在业务代码里硬编码字符串拼接。
 */
public final class RedisKeys {

    private RedisKeys() {
    }

    /** 有效 token 登记，TTL=令牌剩余有效期。 */
    public static String token(String jti) {
        return "auth:token:" + jti;
    }

    /** 登出/强制下线黑名单（ADR-15）。 */
    public static String tokenBlacklist(String jti) {
        return "auth:blacklist:" + jti;
    }

    /** 登录失败计数，TTL 15 分钟。 */
    public static String loginFail(String account) {
        return "auth:fail:" + account;
    }

    /** 用户会话 jti 集合（强制下线用）。 */
    public static String userSessions(long userId) {
        return "auth:sessions:" + userId;
    }

    /** 角色权限缓存。 */
    public static String rolePermissions(String roleCode) {
        return "auth:perm:" + roleCode;
    }

    public static String userInfo(long userId) {
        return "user:info:" + userId;
    }

    public static String userPortrait(long studentId) {
        return "user:portrait:" + studentId;
    }

    public static String idempotent(String key) {
        return "idem:" + key;
    }
}
