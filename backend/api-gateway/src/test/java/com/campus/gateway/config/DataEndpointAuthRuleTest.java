package com.campus.gateway.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 数据类接口的角色规则（第十六轮 t50）。
 *
 * <h3>为什么网关要补这层，既然服务内已有 @PreAuthorize</h3>
 * data-service 的每个接口都有权限点校验，L2 是有效的——<b>任务描述里「STUDENT 登录即可
 * 看全校数据」并不成立</b>（STUDENT 角色没有 data:* 权限点，会被 30001 拦）。
 *
 * <p>但 L1 不拦意味着「任何登录用户都能打到 data-service」，纵深只有一层。
 * 网关拒在入口，就不依赖每个服务都记得写注解——新加一个没写 @PreAuthorize 的接口时，
 * 有 L1 兜底和没有是两回事。
 *
 * <p>ai-service 的 ModelStatusController 确实<b>没有</b> @PreAuthorize，那条是真实缺口。
 */
class DataEndpointAuthRuleTest {

    private AuthRuleMatcher matcher;

    @BeforeEach
    void setUp() {
        AuthRulesProperties properties = new AuthRulesProperties();
        properties.setInternalToken("test-internal-token");
        matcher = new AuthRuleMatcher(properties);
    }

    // ---------------------------------------------------------------- 越权被拒（核心）

    /**
     * STUDENT 不在 /api/data/overview 的允许角色内。
     *
     * <p>这是本任务的核心验收点。只测「ADMIN 能过」证明不了任何事——粗规则下管理员
     * 本来就能过，断言恒真。
     */
    @Test
    @DisplayName("STUDENT 调 /api/data/overview 被拒：不在允许角色内")
    void studentCannotReadOverview() {
        AuthRuleMatcher.Match match = matcher.match("/api/data/overview");

        assertThat(match.decision()).isEqualTo(AuthRuleMatcher.Decision.ROLE_REQUIRED);
        assertThat(match.roles()).doesNotContain("STUDENT");
    }

    @Test
    @DisplayName("STUDENT 调 /api/data/jobs/{job}/trigger 被拒：会起后台作业")
    void studentCannotTriggerJob() {
        AuthRuleMatcher.Match match = matcher.match("/api/data/jobs/portrait-batch/trigger");

        assertThat(match.decision()).isEqualTo(AuthRuleMatcher.Decision.ROLE_REQUIRED);
        assertThat(match.roles()).doesNotContain("STUDENT");
        assertThat(match.roles()).containsExactly("ADMIN");
    }

    @Test
    @DisplayName("STUDENT 调 /api/ai/status 被拒")
    void studentCannotReadModelStatus() {
        AuthRuleMatcher.Match match = matcher.match("/api/ai/status");

        assertThat(match.decision()).isEqualTo(AuthRuleMatcher.Decision.ROLE_REQUIRED);
        assertThat(match.roles()).doesNotContain("STUDENT");
    }

    // ---------------------------------------------------------------- 合法角色通过

    @Test
    @DisplayName("ADMIN 与 TEACHER 可读数据概览（契约 §3.1 逐字）")
    void adminAndTeacherCanReadOverview() {
        assertThat(matcher.match("/api/data/overview").roles())
                .containsExactly("ADMIN", "TEACHER");
    }

    @Test
    @DisplayName("TEACHER 不被 overview 规则误伤——这是「不能加 /api/data/** = ADMIN」的原因")
    void teacherNotBlockedFromOverview() {
        // 若把规则写成 /api/data/** = ADMIN，TEACHER 会被挡在 overview 外面。
        // 契约 §3.1 明确 TEACHER 可读，所以规则必须精确到接口。
        assertThat(matcher.match("/api/data/overview").roles()).contains("TEACHER");
    }

    @Test
    @DisplayName("触发作业仅 ADMIN（契约 §3.3 逐字）")
    void triggerIsAdminOnly() {
        assertThat(matcher.match("/api/data/jobs/portrait-batch/trigger").roles())
                .containsExactly("ADMIN");
    }

    // ---------------------------------------------------------------- 未收紧的路径保持原样

    /**
     * 契约未标角色的四个接口：评审确认「从严补 ADMIN」。
     *
     * <p>依据不是「治理类应从严重」（那是拿推断当契约），而是这些接口的 L2 权限点
     * （data:quality:read / data:dict:read / data:ods:read / data:job:read）**目前只授予 ADMIN**。
     * 网关补 ADMIN 只是把服务内已有的事实复述到 L1，不改变任何现有可达性。
     *
     * <p><b>耦合点</b>：若契约将来给 TEACHER 授予这些权限点，L1 必须同步放开——
     * 否则会出现「服务内允许、网关拒掉」的错位，而这种错位排查起来很难（日志上只看到 30001）。
     */
    @Test
    @DisplayName("契约未标角色的四个接口按确认补 ADMIN（L2 权限点目前只有 ADMIN）")
    void unspecifiedDataPathsNowRequireAdmin() {
        assertThat(matcher.match("/api/data/quality/2026-11-22").roles())
                .containsExactly("ADMIN");
        assertThat(matcher.match("/api/data/dict/tables").roles())
                .containsExactly("ADMIN");
        assertThat(matcher.match("/api/data/ods/counts").roles())
                .containsExactly("ADMIN");
        assertThat(matcher.match("/api/data/jobs").roles())
                .containsExactly("ADMIN");
        // 学生全部被拒
        for (String p : new String[]{"/api/data/quality/2026-11-22", "/api/data/dict/tables",
                "/api/data/ods/counts", "/api/data/jobs"}) {
            assertThat(matcher.match(p).roles()).doesNotContain("STUDENT");
        }
    }

    @Test
    @DisplayName("同前缀的其他服务路径不被误伤")
    void otherPrefixesUnaffected() {
        assertThat(matcher.match("/api/users/me").decision())
                .isEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
        assertThat(matcher.match("/api/graph/subgraph").decision())
                .isEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
    }

    @Test
    @DisplayName("ADMIN 可读模型状态（契约 §6.5 逐字）")
    void adminStatusAllowed() {
        assertThat(matcher.match("/api/ai/status").roles()).containsExactly("ADMIN");
    }

    @Test
    @DisplayName("规则 order 小于 authenticatedPrefixes：否则永远不会被命中")
    void ruleOrderPrecedesPrefixFallback() {
        // 直接验证「命中角色规则」而不是「落在登录即可」——这就是 order 是否生效的判据。
        // 若 order 排到 authenticatedPrefixes 之后（比如 999），这里会拿到 AUTHENTICATED。
        assertThat(matcher.match("/api/data/overview").decision())
                .isNotEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
    }
}
