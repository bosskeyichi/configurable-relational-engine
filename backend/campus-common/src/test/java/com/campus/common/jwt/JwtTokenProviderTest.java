package com.campus.common.jwt;

import com.campus.common.auth.DataScope;
import com.campus.common.auth.UserPrincipal;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * JWT 契约单测：claims 字段、过期判定、篡改签名、口令长度校验。
 */
class JwtTokenProviderTest {

    /**
     * 测试专用密钥。
     *
     * <p>刻意不引用生产配置：生产侧已无默认密钥（{@code JwtProperties.secret} 为空串，
     * 缺失时启动失败）。测试必须自带一份固定值才能断言"签发的令牌能被同一密钥解析"，
     * 但这个值只存在于测试代码里，<b>不得</b>被任何 main 源码或 yml 引用。
     *
     * <p>用固定串而不是随机串：令牌断言（claims 契约、过期判定）要求同一次运行内可复现。
     */
    private static final String TEST_SECRET = "test-only-jwt-secret-key-for-unit-tests-32b";
    private static final String SECRET = TEST_SECRET;

    private JwtTokenProvider provider;

    @BeforeEach
    void setUp() {
        JwtConfigProperties props = new JwtConfigProperties();
        props.setSecret(SECRET);
        provider = new JwtTokenProvider(props.toProperties());
    }

    private static UserPrincipal principal() {
        return new UserPrincipal(10001L, "20210001", "张三", List.of("COUNSELOR"),
                List.of("user:student:list", "user:warning:follow"), DataScope.clazz("301"));
    }

    @Test
    @DisplayName("签发的 access token 携带 userId/roles/perms/scope/jti/type")
    void claimsContract() {
        String token = provider.createAccessToken(principal());
        Claims claims = provider.parse(token);

        assertThat(claims.getSubject()).isEqualTo("10001");
        assertThat(claims.get("account")).isEqualTo("20210001");
        assertThat(claims.get("name")).isEqualTo("张三");
        assertThat(claims.get("scope")).isEqualTo("CLASS:301");
        assertThat(claims.get("type")).isEqualTo("access");
        assertThat(claims.getId()).isNotBlank();
        assertThat(claimList(claims, "roles")).containsExactly("COUNSELOR");
        assertThat(claimList(claims, "perms")).containsExactly("user:student:list", "user:warning:follow");
    }

    private static List<String> claimList(Claims claims, String key) {
        Object raw = claims.get(key);
        return raw instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }

    @Test
    @DisplayName("还原身份后数据范围为 CLASS:301，权限点可判定")
    void toPrincipalRoundTrip() {
        UserPrincipal p = provider.toPrincipal(provider.parse(provider.createAccessToken(principal())));
        assertThat(p.getScope().getType()).isEqualTo(DataScope.Type.CLASS);
        assertThat(p.getScope().getValue()).isEqualTo("301");
        assertThat(p.hasPermission("user:warning:follow")).isTrue();
        assertThat(p.hasPermission("auth:user:list")).isFalse();
    }

    @Test
    @DisplayName("学号 claim：登记过就带、往返一致（A-03 的唯一传递路径）")
    void studentIdClaimRoundTrip() {
        UserPrincipal withStudent = new UserPrincipal(1L, "zhangsan", 20210001L, "张三",
                List.of("STUDENT"), List.of("user:portrait:self"), DataScope.SELF);

        Claims claims = provider.parse(provider.createAccessToken(withStudent));
        // JJWT 把小整数读成 Integer，按数值比较而不是按装箱类型
        assertThat(((Number) claims.get(JwtTokenProvider.CLAIM_STUDENT_ID)).longValue()).isEqualTo(20210001L);
        // account 不是学号，两者必须分开
        assertThat(claims.get("account")).isEqualTo("zhangsan");
        assertThat(provider.toPrincipal(claims).getStudentId()).isEqualTo(20210001L);
    }

    @Test
    @DisplayName("学号 claim：未登记就不签，还原后仍为 null（不回退 account/userId）")
    void studentIdClaimAbsentWhenUnbound() {
        UserPrincipal noStudent = new UserPrincipal(10001L, "20210001", null, "李老师",
                List.of("TEACHER"), List.of("user:student:list"), DataScope.college("1"));

        Claims claims = provider.parse(provider.createAccessToken(noStudent));
        assertThat(claims.get(JwtTokenProvider.CLAIM_STUDENT_ID)).isNull();
        var restored = provider.toPrincipal(claims);
        // account 是全数字也不许被当成学号
        assertThat(restored.getStudentId()).isNull();
        assertThat(restored.getUserId()).isEqualTo(10001L);
    }

    @Test
    @DisplayName("refresh token 的 type=refresh，且 TTL 为 7 天")
    void refreshTokenType() {
        Claims claims = provider.parse(provider.createRefreshToken(principal()));
        assertThat(claims.get("type")).isEqualTo("refresh");
        long ttlSeconds = (claims.getExpiration().getTime() - claims.getIssuedAt().getTime()) / 1000;
        assertThat(ttlSeconds).isEqualTo(604800L);
    }

    @Test
    @DisplayName("篡改签名必须解析失败")
    void tamperedTokenRejected() {
        String token = provider.createAccessToken(principal());
        String tampered = token.substring(0, token.length() - 3) + "abc";
        assertThatThrownBy(() -> provider.parse(tampered)).isInstanceOf(JwtException.class);
        assertThat(provider.parseQuietly(tampered)).isNull();
    }

    @Test
    @DisplayName("过期令牌抛 ExpiredJwtException（网关映射 20002）")
    void expiredToken() {
        JwtConfigProperties props = new JwtConfigProperties();
        props.setSecret(SECRET);
        props.setAccessTokenTtlSeconds(-10L);
        JwtTokenProvider expired = new JwtTokenProvider(props.toProperties());
        String token = expired.createAccessToken(principal());
        assertThatThrownBy(() -> provider.parse(token)).isInstanceOf(ExpiredJwtException.class);
    }

    @Test
    @DisplayName("密钥短于 32 字节直接拒绝启动（HS256 要求）")
    void shortSecretRejected() {
        JwtConfigProperties props = new JwtConfigProperties();
        props.setSecret("too-short");
        assertThatThrownBy(() -> new JwtTokenProvider(props.toProperties()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32");
    }

    // ---------------------------------------------------------------- 启动校验（空密钥）

    @Test
    @DisplayName("默认配置（未设 secret）启动即失败，不是告警后继续跑")
    void emptySecretRejectedAtStartup() {
        // 不调 setSecret：模拟"漏配 JWT_SECRET 的环境"
        JwtConfigProperties props = new JwtConfigProperties();

        assertThatThrownBy(() -> new JwtTokenProvider(props.toProperties()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET")
                .hasMessageContaining("Nacos");
    }

    @Test
    @DisplayName("错误消息指明配置来源：JWT_SECRET 环境变量或 Nacos campus.jwt.secret")
    void errorMessageNamesTheSources() {
        JwtProperties props = new JwtProperties();
        props.setSecret("");

        assertThatThrownBy(() -> new JwtTokenProvider(props))
                .isInstanceOf(IllegalStateException.class)
                // 只说"secret 为空"运维不知道该改哪里，必须把两个来源都写出来
                .hasMessageContaining("JWT_SECRET")
                .hasMessageContaining("campus.jwt.secret");
    }

    @Test
    @DisplayName("null 密钥同样拒绝（Nacos 键被删时绑定出来是 null 而不是空串）")
    void nullSecretRejected() {
        JwtProperties props = new JwtProperties();
        props.setSecret(null);

        assertThatThrownBy(() -> new JwtTokenProvider(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未配置");
    }

    @Test
    @DisplayName("全空白密钥同样拒绝：只填空格等于没配")
    void blankSecretRejected() {
        JwtProperties props = new JwtProperties();
        props.setSecret("   ");

        assertThatThrownBy(() -> new JwtTokenProvider(props))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("非空合法密钥正常启动并可签发/解析令牌")
    void validSecretStarts() {
        JwtProperties props = new JwtProperties();
        props.setSecret(TEST_SECRET);

        JwtTokenProvider p = new JwtTokenProvider(props);
        String token = p.createAccessToken(principal());

        assertThat(p.parse(token).getSubject()).isEqualTo("10001");
    }

    @Test
    @DisplayName("生产配置类不带默认密钥：new JwtProperties() 的 secret 是空串")
    void productionDefaultsHaveNoSecret() {
        // 这条是回归防线：任何人把默认值加回去，这里立刻红
        assertThat(new JwtProperties().getSecret())
                .as("JwtProperties 不得有默认密钥——仓库里的默认值等于公开的伪造令牌能力")
                .isEmpty();
        assertThat(new JwtConfigProperties().getSecret())
                .as("JwtConfigProperties 不得有默认密钥")
                .isEmpty();
    }
}
