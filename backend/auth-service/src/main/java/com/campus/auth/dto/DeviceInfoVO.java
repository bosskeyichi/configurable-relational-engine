package com.campus.auth.dto;

/**
 * 设备列表项（契约 §1.10）。
 *
 * <p>时间字段用 epoch 毫秒而不是格式化字符串：前端要按浏览器本地时区渲染，
 * 服务端格式化会把服务端时区固化进响应。
 */
public class DeviceInfoVO {

    private String deviceId;
    private String deviceName;
    private String platform;
    private long firstLoginAt;
    private long lastActiveAt;
    private String lastIp;
    private String userAgent;

    public String getDeviceId() {
        return deviceId;
    }

    public void setDeviceId(String deviceId) {
        this.deviceId = deviceId;
    }

    public String getDeviceName() {
        return deviceName;
    }

    public void setDeviceName(String deviceName) {
        this.deviceName = deviceName;
    }

    public String getPlatform() {
        return platform;
    }

    public void setPlatform(String platform) {
        this.platform = platform;
    }

    public long getFirstLoginAt() {
        return firstLoginAt;
    }

    public void setFirstLoginAt(long firstLoginAt) {
        this.firstLoginAt = firstLoginAt;
    }

    public long getLastActiveAt() {
        return lastActiveAt;
    }

    public void setLastActiveAt(long lastActiveAt) {
        this.lastActiveAt = lastActiveAt;
    }

    public String getLastIp() {
        return lastIp;
    }

    public void setLastIp(String lastIp) {
        this.lastIp = lastIp;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public void setUserAgent(String userAgent) {
        this.userAgent = userAgent;
    }
}
