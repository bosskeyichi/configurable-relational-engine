package com.campus.auth.security;

import com.campus.auth.dto.DeviceInfoVO;
import com.campus.common.api.ErrorCode;
import com.campus.common.exception.BizException;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * 设备维度的会话管理：登录登记、刷新续期、列表、撤销。
 *
 * <p>与 {@link DeviceSessionStore} 的分工：Store 只认 Redis 键，不懂 HTTP 语义；
 * 这里负责把 User-Agent 翻译成可读设备名与平台、把"撤销"翻译成对调用方的结果，
 * 以及"撤销自己正在用的设备"这类只有业务层才看得出的边界。
 */
@Component
public class DeviceManager {

    private final DeviceSessionStore store;

    public DeviceManager(DeviceSessionStore store) {
        this.store = store;
    }

    /**
     * 登录登记。
     *
     * @param deviceId   客户端上报的持久化标识，可为空（服务端生成）
     * @param deviceName 客户端上报的可读名，可为空（由 User-Agent 推导）
     * @param platform   客户端上报的平台，可为空（由 User-Agent 推导）
     */
    public DeviceSessionStore.Registered register(long userId, String deviceId, String deviceName,
                                                  String platform, String ip, String userAgent,
                                                  String accessJti, String refreshJti) {
        String resolvedPlatform = platform == null || platform.isBlank()
                ? platformOf(userAgent) : platform.trim();
        String resolvedName = deviceName == null || deviceName.isBlank()
                ? deviceNameOf(userAgent) : deviceName.trim();
        return store.register(new DeviceSessionStore.Registration(userId, deviceId, resolvedName,
                resolvedPlatform, ip, userAgent, accessJti, refreshJti,
                store.getAccessTtlSeconds(), store.getRefreshTtlSeconds()));
    }

    /** 刷新时把设备活跃时间与令牌归属一起更新。 */
    public void onRefresh(long userId, String deviceId, String accessJti, String refreshJti,
                          String ip, String userAgent) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        store.touch(userId, deviceId, ip, userAgent);
        store.rebindTokens(userId, deviceId, accessJti, refreshJti,
                store.getAccessTtlSeconds(), store.getRefreshTtlSeconds());
    }

    public List<DeviceInfoVO> list(long userId) {
        return store.list(userId).stream().map(DeviceManager::toVO).toList();
    }

    /**
     * 撤销一台设备。
     *
     * <p>允许撤销自己正在用的设备：那等价于"在这台机器上退出登录"，
     * 用户在多设备列表里点自己那行时不该收到错误。撤销后本次响应正常返回，
     * 该设备的 access/refresh 立刻失效。
     *
     * @return true 表示该设备此前在线并已撤销；false 表示账号下没有这台设备
     */
    public boolean revoke(long userId, String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "deviceId 不能为空");
        }
        // 设备不存在（已撤销、已过期、或根本不是这个账号的）返回 false 而不是报错：
        // 撤销的目标状态是"这台设备不再在线"，它已经成立，报 4xx 只会让调用方重试一件已完成的事。
        return store.revoke(userId, deviceId.trim());
    }

    public boolean isRefreshRevoked(String refreshJti) {
        return store.isRefreshRevoked(refreshJti);
    }

    public String deviceIdOfRefresh(String refreshJti) {
        return store.deviceIdOfRefresh(refreshJti);
    }

    public String deviceIdOfAccess(String accessJti) {
        return store.deviceIdOfAccess(accessJti);
    }

    public void unbindAccess(long userId, String accessJti) {
        store.unbindAccess(userId, accessJti);
    }

    /** 清空账号下全部设备记录（强制下线、账号禁用时调用）。 */
    public int clearAll(long userId) {
        return store.clearAll(userId);
    }

    public int getMaxSessions() {
        return store.getMaxSessions();
    }

    /** 单会话是否开启：开启时新登录顶掉该账号全部旧设备。 */
    public boolean isSingleSession() {
        return store.isSingleSession();
    }

    private static DeviceInfoVO toVO(DeviceSession session) {
        DeviceInfoVO vo = new DeviceInfoVO();
        vo.setDeviceId(session.deviceId());
        vo.setDeviceName(session.deviceName());
        vo.setPlatform(session.platform());
        vo.setFirstLoginAt(session.firstLoginAt());
        vo.setLastActiveAt(session.lastActiveAt());
        vo.setLastIp(session.lastIp());
        vo.setUserAgent(session.userAgent());
        return vo;
    }

    /**
     * 从 User-Agent 推平台。
     *
     * <p>只做粗分类，不引第三方 UA 解析库：设备列表里的"平台"只是给人看的辅助列，
     * 判错不影响任何鉴权判定。
     */
    static String platformOf(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return "unknown";
        }
        String ua = userAgent.toLowerCase(Locale.ROOT);
        if (ua.contains("android")) {
            return "android";
        }
        if (ua.contains("iphone") || ua.contains("ipad") || ua.contains("ios")) {
            return "ios";
        }
        if (ua.contains("windows")) {
            return "windows";
        }
        if (ua.contains("macintosh") || ua.contains("mac os")) {
            return "mac";
        }
        if (ua.contains("linux")) {
            return "linux";
        }
        return "web";
    }

    /** 从 User-Agent 推可读设备名；推不出时给"未知设备"，不留空串。 */
    static String deviceNameOf(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return "未知设备";
        }
        String ua = userAgent.toLowerCase(Locale.ROOT);
        String browser = ua.contains("edg/") ? "Edge"
                : ua.contains("chrome/") ? "Chrome"
                : ua.contains("firefox/") ? "Firefox"
                : ua.contains("safari/") ? "Safari"
                : "浏览器";
        String os = switch (platformOf(userAgent)) {
            case "android" -> "Android";
            case "ios" -> "iOS";
            case "windows" -> "Windows";
            case "mac" -> "macOS";
            case "linux" -> "Linux";
            default -> "Web";
        };
        return os + " · " + browser;
    }
}
