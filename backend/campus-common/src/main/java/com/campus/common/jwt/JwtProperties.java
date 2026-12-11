package com.campus.common.jwt;

/**
 * JWT 配置（{@code campus.jwt.*}，权威值放 Nacos）。
 *
 * <p><b>secret 没有默认值，这是刻意的。</b>此前这里写着一个固定串，
 * 而那个串公开在仓库里——任何拿到仓库的人都能用它伪造任意用户的令牌。
 * 更糟的是它让"漏配 JWT_SECRET"的环境静默地用一个众所周知的密钥跑起来，
 * 而所有功能看起来完全正常。
 *
 * <p>现在空值会在 {@link JwtTokenProvider} 的构造期直接失败，把配置缺失
 * 从"运行期的静默弱密钥"变成"启动期的显式错误"。
 */
public class JwtProperties {

    /**
     * HS256 密钥，长度 ≥32 字节。**必须**由 {@code JWT_SECRET} 环境变量或 Nacos 提供。
     *
     * <p>默认空串而不是 null：空串让 {@code getSecret().isBlank()} 这类判断不必做空值分支，
     * 而"没配"与"配了个空串"在这里是同一件事——都不该启动。
     */
    private String secret = "";

    /** 访问令牌有效期（秒），契约 §1.2 expiresIn=7200。 */
    private long accessTokenTtlSeconds = 7200;

    /** 刷新令牌有效期（秒），契约要求 7 天。 */
    private long refreshTokenTtlSeconds = 7 * 24 * 3600L;

    private String issuer = "campus-auth";

    /**
     * 旧密钥列表，仅用于验签，不用于签发。逗号分隔，由 {@code JWT_SECRET_PREVIOUS} 提供。
     *
     * <p>为什么需要它：轮换密钥时，如果把旧密钥直接删掉，所有已签发但还没过期的令牌
     * 会立刻失效——用户被强制下线，正在跑的任务断在半路。轮换的正确做法是
     * 「新密钥签发 + 新旧都验签」，等最长令牌有效期（刷新令牌 7 天）过去后再移除旧密钥。
     *
     * <p>顺序有意义：第一个是「即将接管」的候选，验签时按顺序尝试。
     * 空值表示没有待退役的密钥，此时行为与轮换前完全一致。
     */
    private String previousSecrets = "";

    public String getPreviousSecrets() {
        return previousSecrets;
    }

    public void setPreviousSecrets(String previousSecrets) {
        this.previousSecrets = previousSecrets;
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
