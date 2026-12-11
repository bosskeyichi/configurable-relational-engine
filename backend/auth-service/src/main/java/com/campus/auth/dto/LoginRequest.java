package com.campus.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 登录入参（API 契约 §1.2）。
 */
public class LoginRequest {

    @NotBlank(message = "account 不能为空")
    private String account;

    @NotBlank(message = "password 不能为空")
    private String password;

    /**
     * 客户端持久化的设备标识（8–64 位字母数字下划线连字符），可空。
     *
     * <p>空值时服务端生成并在响应里回传，客户端下次登录带上它才算同一台设备；
     * 不校验格式之外的语义——标识的生成策略属于客户端，服务端只保证它不污染 Redis 键。
     */
    private String deviceId;

    /** 可读设备名，如"Windows · Chrome"；空值时由 User-Agent 推导。 */
    private String deviceName;

    /** 平台标识 web/ios/android/windows/mac/linux；空值时由 User-Agent 推导。 */
    private String platform;

    public String getAccount() {
        return account;
    }

    public void setAccount(String account) {
        this.account = account;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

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
}
