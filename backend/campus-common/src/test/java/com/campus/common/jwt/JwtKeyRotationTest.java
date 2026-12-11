package com.campus.common.jwt;

import com.campus.common.auth.UserPrincipal;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * JWT 密钥轮换。
 *
 * <p>核心契约：<b>新密钥签发，新旧都验签</b>。
 * 少了任何一半，轮换都会出事——只认新密钥会让存量令牌全部失效（用户被强制下线），
 * 只认旧密钥则轮换没有生效。
 */
class JwtKeyRotationTest {

    private static final String OLD_SECRET = "old-secret-for-rotation-test-32bytes-min";
    private static final String NEW_SECRET = "new-secret-for-rotation-test-32bytes-min";

    private JwtProperties props(String secret, String previous) {
        JwtProperties p = new JwtProperties();
        p.setSecret(secret);
        p.setPreviousSecrets(previous);
        return p;
    }

    private UserPrincipal principal() {
        // 用带 permissions 的构造器：签发时需要把权限点写进 claims
        return new UserPrincipal(1L, "20210001", "张三",
                List.of("STUDENT"), List.of("user:profile:read"),
                com.campus.common.auth.DataScope.SELF);
    }

    @Test
    @DisplayName("轮换后：旧密钥签发的令牌仍能验过（不让存量用户掉线）")
    void oldTokenStillValidAfterRotation() {
        JwtTokenProvider before = new JwtTokenProvider(props(OLD_SECRET, ""));
        String oldToken = before.createAccessToken(principal());

        // 轮换：新密钥签发，旧密钥只验签
        JwtTokenProvider after = new JwtTokenProvider(props(NEW_SECRET, OLD_SECRET));
        Claims claims = after.parse(oldToken);
        assertEquals("20210001", claims.get(JwtTokenProvider.CLAIM_ACCOUNT));
    }

    @Test
    @DisplayName("轮换后：新令牌用主密钥签发，且能被验过")
    void newTokenSignedByPrimary() {
        JwtTokenProvider after = new JwtTokenProvider(props(NEW_SECRET, OLD_SECRET));
        String token = after.createAccessToken(principal());

        // 只用新密钥的实例也能验过 → 证明签发确实用的主密钥
        JwtTokenProvider primaryOnly = new JwtTokenProvider(props(NEW_SECRET, ""));
        assertEquals("20210001", primaryOnly.parse(token).get(JwtTokenProvider.CLAIM_ACCOUNT));
    }

    @Test
    @DisplayName("两把密钥都不认识的三方令牌必须被拒")
    void unknownTokenRejected() {
        JwtTokenProvider provider = new JwtTokenProvider(
                props(NEW_SECRET, "another-old-secret-32bytes-minimum-len"));
        JwtTokenProvider stranger = new JwtTokenProvider(
                props("stranger-secret-32bytes-minimum-length-ok", ""));
        String foreign = stranger.createAccessToken(principal());
        assertThrows(JwtException.class, () -> provider.parse(foreign));
    }

    @Test
    @DisplayName("旧密钥与主密钥重复时跳过，不重复进验签表")
    void duplicatePreviousIgnored() {
        JwtTokenProvider provider = new JwtTokenProvider(props(NEW_SECRET, NEW_SECRET));
        // 仍能正常签发与验签，说明重复项被跳过而不是抛错
        String token = provider.createAccessToken(principal());
        assertEquals("20210001", provider.parse(token).get(JwtTokenProvider.CLAIM_ACCOUNT));
    }

    @Test
    @DisplayName("旧密钥过短只告警跳过，不阻断启动")
    void shortPreviousDoesNotBlockStartup() {
        // 主密钥合法、旧密钥只有 5 字节：应该起得来，只是旧密钥那条被跳过
        JwtTokenProvider provider = new JwtTokenProvider(props(NEW_SECRET, "short"));
        String token = provider.createAccessToken(principal());
        assertEquals("20210001", provider.parse(token).get(JwtTokenProvider.CLAIM_ACCOUNT));
    }

    @Test
    @DisplayName("未配置旧密钥时行为与轮换前一致")
    void noRotationConfigured() {
        JwtTokenProvider provider = new JwtTokenProvider(props(NEW_SECRET, ""));
        String token = provider.createAccessToken(principal());
        assertEquals("20210001", provider.parse(token).get(JwtTokenProvider.CLAIM_ACCOUNT));
    }
}
