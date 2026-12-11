package com.campus.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 刷新令牌入参（API 契约 §1.3）。
 */
public class RefreshRequest {

    @NotBlank(message = "refreshToken 不能为空")
    private String refreshToken;

    public String getRefreshToken() {
        return refreshToken;
    }

    public void setRefreshToken(String refreshToken) {
        this.refreshToken = refreshToken;
    }
}
