package com.campus.gateway.config;

import org.springframework.util.AntPathMatcher;

import java.util.Comparator;
import java.util.List;

/**
 * 路径鉴权规则匹配（L1 路径级，ADR-06）。
 */
public class AuthRuleMatcher {

    /** 管理端口双通道里"角色通道"要求的角色码。 */
    public static final String ADMIN_ROLE = "ADMIN";

    private final AntPathMatcher matcher = new AntPathMatcher();

    private final AuthRulesProperties properties;

    public AuthRuleMatcher(AuthRulesProperties properties) {
        this.properties = properties;
    }

    /**
     * 鉴权决策。
     *
     * <p>{@code INTERNAL_OR_ADMIN} 是管理端口的双通道：内部令牌（运维脚本）或 ADMIN 角色（系统管理员）。
     * 与 {@code ROLE_REQUIRED} 的区别是它先看内部令牌——运维调用没有 JWT，不能要求先登录；
     * 与"登录即可"的区别是普通登录用户不在通道内。
     *
     * <p>为什么不是单通道：只认内部令牌会把 ADMIN 也挡在门外（运维用管理员账号手工调用会失败），
     * 只认 ADMIN 则等于把运维权限发给业务管理员、且运维脚本必须伪造用户身份。
     */
    public enum Decision { PUBLIC, ANONYMOUS, AUTHENTICATED, ROLE_REQUIRED, INTERNAL_OR_ADMIN, DENY }

    /**
     * 匹配结果。
     *
     * @param decision 决策
     * @param roles    当 {@code ROLE_REQUIRED} 时要求的角色集合
     */
    public record Match(Decision decision, List<String> roles) {
    }

    public Match match(String path) {
        if (matchesAny(properties.getPublicPaths(), path)) {
            return new Match(Decision.PUBLIC, List.of());
        }
        if (matchesAny(properties.getAnonymousPaths(), path)) {
            return new Match(Decision.ANONYMOUS, List.of());
        }
        List<AuthRulesProperties.Rule> rules = properties.getRules().stream()
                .sorted(Comparator.comparingInt(AuthRulesProperties.Rule::getOrder))
                .toList();
        for (AuthRulesProperties.Rule rule : rules) {
            if (rule.getPath() != null && matcher.match(rule.getPath(), path)) {
                // internalOnly 必须先于普通角色判断：它是"内部令牌或 ADMIN"的双通道，
                // 不能落到下面"空角色 = 登录即可"的分支，否则普通用户也能进
                if (rule.isInternalOnly()) {
                    return new Match(Decision.INTERNAL_OR_ADMIN, List.of(ADMIN_ROLE));
                }
                if (rule.getRoles() == null || rule.getRoles().isEmpty()) {
                    return new Match(Decision.AUTHENTICATED, List.of());
                }
                return new Match(Decision.ROLE_REQUIRED, rule.getRoles());
            }
        }
        if (matchesAny(properties.getAuthenticatedPrefixes(), path)) {
            return new Match(Decision.AUTHENTICATED, List.of());
        }
        return new Match(Decision.DENY, List.of());
    }

    /**
     * 校验内部调用令牌。命中 {@code internalOnly} 规则后由调用方（网关过滤器）用它判定放行。
     *
     * <p>放在这里而不是过滤器里：令牌的期望值属于规则配置，比对逻辑跟配置放一起，
     * 少一处"过滤器自己去 properties 里捞字段"的耦合。
     *
     * <p>配置为空时一律不通过——宁可内部调用失败，也不要"没配令牌就默认放行"。
     *
     * @param token 请求头 {@code X-Internal-Token} 的原值，可为 null
     */
    public boolean isInternalTokenValid(String token) {
        String expected = properties.getInternalToken();
        if (expected == null || expected.isBlank()) {
            return false;
        }
        return expected.equals(token);
    }

    /**
     * 规则匹配：AntPath 优先；以 "/" 结尾的前缀模式（如 {@code /api/}）额外按 startsWith 判定，
     * 因为 AntPathMatcher 不把 {code /api/} 视为 {@code /api/users/me} 的前缀。
     */
    private boolean matchesAny(List<String> patterns, String path) {
        if (patterns == null) {
            return false;
        }
        for (String pattern : patterns) {
            if (pattern == null || pattern.isBlank()) {
                continue;
            }
            if (matcher.match(pattern, path)) {
                return true;
            }
            if (pattern.endsWith("/") && path.startsWith(pattern)) {
                return true;
            }
        }
        return false;
    }
}
