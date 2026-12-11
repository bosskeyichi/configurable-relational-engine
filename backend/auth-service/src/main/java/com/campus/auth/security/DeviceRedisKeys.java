package com.campus.auth.security;

/**
 * 设备会话相关的 Redis 键。
 *
 * <p>为什么没有并进 {@link com.campus.common.constant.RedisKeys}：那是跨服务共享的冻结键规范，
 * 改动它会连带影响所有服务的键表评审范围；本次改动边界只到 auth-service，
 * 所以先把新键集中在这里，等键规范统一修订时再迁入共享常量。
 *
 * <p>所有键都带 userId 前缀：设备列表按账号隔离，两个账号即使用了同一个 deviceId
 * （浏览器指纹复用、客户端写死默认值都可能造成）也不会互相覆盖会话。
 */
public final class DeviceRedisKeys {

    private DeviceRedisKeys() {
    }

    /** 账号名下已登记的 deviceId 集合。 */
    public static String deviceSet(long userId) {
        return "auth:dev:set:" + userId;
    }

    /** 单个设备的元信息（Hash：deviceId/deviceName/platform/firstLoginAt/lastActiveAt/lastIp/userAgent）。 */
    public static String deviceInfo(long userId, String deviceId) {
        return "auth:dev:info:" + userId + ":" + deviceId;
    }

    /** 设备当前持有的 refresh jti；撤销后删除，使该设备的 refresh 无法续期。 */
    public static String deviceRefresh(long userId, String deviceId) {
        return "auth:dev:refresh:" + userId + ":" + deviceId;
    }

    /** refresh jti → deviceId 反查。刷新令牌本身不带设备 claim（JWT 签发在 campus-common，本次不改），
     *  只能靠这层映射判断"这条 refresh 属于哪台设备"。 */
    public static String refreshOwner(String jti) {
        return "auth:dev:refresh:owner:" + jti;
    }

    /** 设备当前持有的 access jti，撤销时按它拉黑，让网关立刻拒绝该设备的访问令牌。 */
    public static String deviceAccess(long userId, String deviceId) {
        return "auth:dev:access:" + userId + ":" + deviceId;
    }

    /** access jti → deviceId 反查，登出时据此定位要下线的设备。 */
    public static String accessOwner(String jti) {
        return "auth:dev:access:owner:" + jti;
    }

    /**
     * 已撤销设备的 refresh jti 标记。
     *
     * <p>没有这个标记时，被撤销设备的旧 refresh 再出现会落进"无设备登记的旧令牌"分支，
     * 被判定为重放并 kickAll(userId)——同账号其它设备跟着掉线，正好是设备管理要避免的误伤。
     */
    public static String revokedRefresh(String jti) {
        return "auth:dev:revoked:" + jti;
    }
}
