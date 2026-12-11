package com.campus.auth.security;

/**
 * 一台设备的会话元信息。
 *
 * <p>时间戳一律用 epoch 毫秒：Redis Hash 里存字符串，避免服务端时区与客户端时区不一致时
 * 出现"首次登录时间比最近活跃时间还晚"这类跨时区错乱。
 *
 * @param deviceId     客户端持久化的设备标识；未提供时由服务端生成
 * @param deviceName   可读设备名（"Windows · Chrome"这类）
 * @param platform     平台标识（web / ios / android / windows / mac / linux）
 * @param firstLoginAt 该设备首次登录时间，重复登录不覆盖
 * @param lastActiveAt 最近一次登录或刷新时间
 * @param lastIp       最近一次登录的客户端 IP
 * @param userAgent    最近一次登录的 User-Agent
 */
public record DeviceSession(String deviceId, String deviceName, String platform,
                            long firstLoginAt, long lastActiveAt, String lastIp, String userAgent) {
}
