package com.campus.gateway.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L1 路径级鉴权规则匹配单测（ADR-06）—— 覆盖契约 §0.4 白名单表。
 *
 * <p>第四轮 admin 收紧（S-01～S-06）也在这里：{@code /api/graph/admin/**} 命中
 * {@code internalOnly} 双通道（内部令牌或 ADMIN），且排在 {@code /api/admin/**} 之前。
 */
class AuthRuleMatcherTest {

    private AuthRuleMatcher matcher;
    private AuthRulesProperties properties;

    @BeforeEach
    void setUp() {
        properties = new AuthRulesProperties();
        properties.setInternalToken("test-internal-token");
        matcher = new AuthRuleMatcher(properties);
    }

    @Test
    @DisplayName("登录/注册/刷新为匿名可访问")
    void anonymousPaths() {
        assertThat(matcher.match("/api/auth/login").decision()).isEqualTo(AuthRuleMatcher.Decision.ANONYMOUS);
        assertThat(matcher.match("/api/auth/register").decision()).isEqualTo(AuthRuleMatcher.Decision.ANONYMOUS);
        assertThat(matcher.match("/api/auth/refresh").decision()).isEqualTo(AuthRuleMatcher.Decision.ANONYMOUS);
    }

    @Test
    @DisplayName("/api/admin/** 仅 ADMIN")
    void adminOnly() {
        AuthRuleMatcher.Match match = matcher.match("/api/admin/users");
        assertThat(match.decision()).isEqualTo(AuthRuleMatcher.Decision.ROLE_REQUIRED);
        assertThat(match.roles()).containsExactly("ADMIN");
    }

    @Test
    @DisplayName("/api/users/me 只需要登录")
    void authenticatedAnyRole() {
        assertThat(matcher.match("/api/users/me").decision()).isEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
    }

    @Test
    @DisplayName("健康检查公开，未知路径拒绝")
    void publicAndDeny() {
        assertThat(matcher.match("/actuator/health").decision()).isEqualTo(AuthRuleMatcher.Decision.PUBLIC);
        assertThat(matcher.match("/internal/secret").decision()).isEqualTo(AuthRuleMatcher.Decision.DENY);
    }

    @Test
    @DisplayName("WebSocket 路径只要求登录（token 在 query）")
    void websocket() {
        assertThat(matcher.match("/ws/notify").decision()).isEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
    }

    // ---------- 第四轮 admin 收紧：内部令牌或 ADMIN 双通道 ----------

    @Test
    @DisplayName("S-05 管理端口命中双通道规则，而不是被 /api/admin/** 抢走")
    void graphAdminMatchesDualChannel() {
        // 这条用例的价值：如果 order 写错（比如也写成 10），排序后 /api/admin/** 会先命中，
        // 结果退化成"ADMIN 角色可调用、内部令牌无门"——运维脚本全部失败，而角色断言仍然会过。
        for (String path : new String[]{
                "/api/graph/admin/demo",
                "/api/graph/admin/backfill-observed-at",
                "/api/graph/admin/import",
                "/api/graph/admin/clear"}) {
            assertThat(matcher.match(path).decision())
                    .as(path).isEqualTo(AuthRuleMatcher.Decision.INTERNAL_OR_ADMIN);
        }
    }

    @Test
    @DisplayName("轨迹重跑命中双通道规则，且不外溢到同前缀的其他接口")
    void trajectoryRerunMatchesDualChannelOnly() {
        // 重跑会写告警仓储：内部令牌或 ADMIN，与 /api/graph/admin/** 同档
        AuthRuleMatcher.Match match = matcher.match("/api/realtime/trajectory/rerun");
        assertThat(match.decision()).isEqualTo(AuthRuleMatcher.Decision.INTERNAL_OR_ADMIN);
        assertThat(match.roles()).containsExactly("ADMIN");

        // 关键反样本：规则若写成 /api/realtime/trajectory/** 通配，这条前缀下将来的登录只读
        // 接口会被一起锁成内部接口，而这种"多了个 403"很难联想到网关配置
        assertThat(matcher.match("/api/realtime/trajectory/track").decision())
                .isEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
        // 相邻的实时接口不受影响
        assertThat(matcher.match("/api/realtime/warnings").decision())
                .isEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
    }

    @Test
    @DisplayName("S-05 双通道要求的角色是 ADMIN（普通登录用户不在通道内）")
    void dualChannelRequiresAdminRole() {
        AuthRuleMatcher.Match match = matcher.match("/api/graph/admin/demo");
        assertThat(match.roles()).containsExactly("ADMIN");
        // 关键：与 /ws/** 的"空角色 = 登录即可"必须是不同决策，否则普通用户也能进管理端口
        assertThat(match.decision()).isNotEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
    }

    @Test
    @DisplayName("S-05 相邻居 /api/graph/** 仍是登录即可，收紧不外溢到整个图服务")
    void graphNonAdminStaysAuthenticated() {
        assertThat(matcher.match("/api/graph/graph").decision())
                .isEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
        assertThat(matcher.match("/api/graph/rank/courses").decision())
                .isEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
    }

    @Test
    @DisplayName("S-01/S-02 内部令牌：缺失、空串、错误值、大小写不符都不通过")
    void internalTokenRejectsMissingAndWrong() {
        assertThat(matcher.isInternalTokenValid(null)).isFalse();
        assertThat(matcher.isInternalTokenValid("")).isFalse();
        assertThat(matcher.isInternalTokenValid("wrong-token")).isFalse();
        assertThat(matcher.isInternalTokenValid("TEST-INTERNAL-TOKEN")).isFalse();
    }

    @Test
    @DisplayName("S-03 正确内部令牌通过")
    void internalTokenAcceptsExactMatch() {
        assertThat(matcher.isInternalTokenValid("test-internal-token")).isTrue();
    }

    @Test
    @DisplayName("K-05 未配置令牌时角色通道仍可用，但令牌通道一律拒绝（不因空配置默认放行）")
    void emptyConfiguredTokenRejectsEverything() {
        AuthRulesProperties blank = new AuthRulesProperties();
        blank.setInternalToken("");
        AuthRuleMatcher blankMatcher = new AuthRuleMatcher(blank);
        assertThat(blankMatcher.isInternalTokenValid(null)).isFalse();
        assertThat(blankMatcher.isInternalTokenValid("")).isFalse();
        assertThat(blankMatcher.isInternalTokenValid("anything")).isFalse();
        // 令牌没配不该把整条规则变成 DENY：ADMIN 角色通道仍要能走通
        assertThat(blankMatcher.match("/api/graph/admin/demo").decision())
                .isEqualTo(AuthRuleMatcher.Decision.INTERNAL_OR_ADMIN);
    }
}
