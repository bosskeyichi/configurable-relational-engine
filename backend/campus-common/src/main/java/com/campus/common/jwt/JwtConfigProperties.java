package com.campus.common.jwt;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code campus.jwt.*} 配置绑定（Nacos 配置中心可覆盖）。
 */
@ConfigurationProperties(prefix = "campus.jwt")
public class JwtConfigProperties {

    /**
     * HS256 密钥。**没有默认值**——理由见 {@link JwtProperties#getSecret()}：
     * 仓库里的默认密钥等于把伪造令牌的能力公开，且让漏配环境静默用弱密钥。
     *
     * <p>与 {@link JwtProperties} 保持同一口径（空串而非 null），两处不一致会让
     * "哪一层负责校验"变得说不清。
     */
    private String secret = "";
    private long accessTokenTtlSeconds = 7200L;
    private long refreshTokenTtlSeconds = 604800L;
    private String issuer = "campus-auth";

    public JwtProperties toProperties() {
        JwtProperties p = new JwtProperties();
        p.setSecret(secret);
        p.setAccessTokenTtlSeconds(accessTokenTtlSeconds);
        p.setRefreshTokenTtlSeconds(refreshTokenTtlSeconds);
        p.setIssuer(issuer);
        return p;
    }

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }

    public long getAccessTokenTtlSeconds() {
        return accessTokenTtlSeconds;
    }

    public void setAccessTokenTtlSeconds(long accessTokenTtlSeconds) {
        this.accessTokenTtlSeconds = accessTokenTtlSeconds;
    }

    public long getRefreshTokenTtlSeconds() {
        return refreshTokenTtlSeconds;
    }

    public void setRefreshTokenTtlSeconds(long refreshTokenTtlSeconds) {
        this.refreshTokenTtlSeconds = refreshTokenTtlSeconds;
    }

    public String getIssuer() {
        return issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }
}
