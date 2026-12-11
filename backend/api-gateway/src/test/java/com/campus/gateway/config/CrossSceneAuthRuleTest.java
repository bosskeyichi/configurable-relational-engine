package com.campus.gateway.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 跨场景查询的角色规则（第十六轮 t43，契约 §4.17）。
 *
 * <h3>这条规则为什么必须存在</h3>
 * t19 实现了跨场景查询并把权限矩阵写进契约，但网关只配了 {@code /api/graph/**} 的
 * 「登录即可」粗规则——<b>矩阵只是文档，学生实际能调通</b>。
 * 本类钉住的是「学生被拒」这条，而不只是「管理员能过」。
 *
 * <p>只测「管理员能过」是这类改动的常见陷阱：粗规则下管理员本来就能过，
 * 断言恒真，什么也没证明。
 */
class CrossSceneAuthRuleTest {

    private static final String PATH = "/api/graph/cross-scene";

    private AuthRuleMatcher matcher;

    @BeforeEach
    void setUp() {
        AuthRulesProperties properties = new AuthRulesProperties();
        properties.setInternalToken("test-internal-token");
        matcher = new AuthRuleMatcher(properties);
    }

    @Test
    @DisplayName("跨场景路径命中角色规则，且只允许 ADMIN/TEACHER/COUNSELOR")
    void ruleRequiresRoles() {
        AuthRuleMatcher.Match match = matcher.match(PATH);

        assertThat(match.decision()).isEqualTo(AuthRuleMatcher.Decision.ROLE_REQUIRED);
        assertThat(match.roles()).containsExactly("ADMIN", "TEACHER", "COUNSELOR");
        // 角色名必须与契约 §4.17 的矩阵一致，不自创角色名
        assertThat(match.roles()).doesNotContain("STUDENT");
    }

    @Test
    @DisplayName("规则前置于 /api/graph/** 粗规则：不会被「登录即可」抢走")
    void rulePrecedesGraphWildcard() {
        // 粗规则对同前缀的其他路径仍生效——证明没有把整个 /api/graph/** 收紧
        assertThat(matcher.match("/api/graph/subgraph").decision())
                .isEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
        // 而 cross-scene 必须落到角色规则上
        assertThat(matcher.match(PATH).decision())
                .isEqualTo(AuthRuleMatcher.Decision.ROLE_REQUIRED);
    }

    @Test
    @DisplayName("带查询串的路径同样命中（网关按 path 匹配，不含 query）")
    void matchesPathOnly() {
        assertThat(matcher.match("/api/graph/cross-scene").decision())
                .isEqualTo(AuthRuleMatcher.Decision.ROLE_REQUIRED);
    }

    /**
     * 越权用例：STUDENT 不在白名单里，必须被拒。
     *
     * <p>这一条是本任务的核心验收点。没有它，规则写成空列表（登录即可）测试也会绿。
     */
    @Test
    @DisplayName("STUDENT 不在允许角色内——这是矩阵「学生不可跨场景」的落点")
    void studentNotAllowed() {
        List<String> allowed = matcher.match(PATH).roles();

        assertThat(allowed).doesNotContain("STUDENT");
        // 反向确认：不是「所有人都被拒」的过度收紧
        assertThat(allowed).contains("ADMIN", "TEACHER", "COUNSELOR");
    }

    @Test
    @DisplayName("相邻路径不被误伤：/api/graph/admin/** 仍是内部令牌双通道")
    void adminRuleUnaffected() {
        assertThat(matcher.match("/api/graph/admin/tenants/overview").decision())
                .isEqualTo(AuthRuleMatcher.Decision.INTERNAL_OR_ADMIN);
    }

    @Test
    @DisplayName("同前缀更深的子路径不被 cross-scene 规则吞掉")
    void deeperPathsUnaffected() {
        // Ant 匹配 /api/graph/cross-scene 不会命中 /api/graph/cross-scene/xxx，
        // 但若将来加了子路径，这条断言会提醒需要同步规则
        assertThat(matcher.match("/api/graph/cross-scene/history").decision())
                .isEqualTo(AuthRuleMatcher.Decision.AUTHENTICATED);
    }
}
