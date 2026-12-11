package com.campus.common.auth;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 网关注入、业务服务还原后的当前用户身份。
 *
 * <p>权限点（如 {@code user:profile:read}）随 JWT 下发，由网关透传为 {@code X-User-Perms}，
 * 业务服务据此完成 L2 权限点级校验（ADR-06）。
 */
public final class UserPrincipal {

    private final long userId;
    private final String account;
    /**
     * 学生业务主键（学号）。
     *
     * <p>只来自账号表里显式登记的那一列，没有任何推断：非学生账号与尚未绑定学号的
     * 学生账号都是 {@code null}。调用方必须自己决定 null 时是报 40002 还是 30002，
     * 不能用 {@code account} 或 {@code userId} 顶替——那正是 A-03 的成因。
     */
    private final Long studentId;
    private final String name;
    private final List<String> roles;
    private final List<String> permissions;
    private final DataScope scope;
    /**
     * 账号所属业务场景（campus / enterprise / hospital）。
     *
     * <p>场景隔离的依据：算法结果、图数据、学生档案都按场景分库分表存，
     * 查询必须按「请求者所属场景」过滤，而不是按「全局当前场景」。
     * 后者会让企业账号读到校园的课程榜（实测：1001 账号能查到 campus 的
     * PageRank 结果），因为全局场景停留在 campus。
     *
     * <p>管理员跨场景作业时为 {@code null}，此时才回落到全局当前场景。
     */
    private final String sceneId;

    public UserPrincipal(long userId, String account, String name, List<String> roles, DataScope scope) {
        this(userId, account, null, name, roles, List.of(), scope, null);
    }

    public UserPrincipal(long userId, String account, String name, List<String> roles,
                         List<String> permissions, DataScope scope) {
        this(userId, account, null, name, roles, permissions, scope, null);
    }

    public UserPrincipal(long userId, String account, Long studentId, String name, List<String> roles,
                         List<String> permissions, DataScope scope) {
        this(userId, account, studentId, name, roles, permissions, scope, null);
    }

    public UserPrincipal(long userId, String account, Long studentId, String name, List<String> roles,
                         List<String> permissions, DataScope scope, String sceneId) {
        this.userId = userId;
        this.account = account;
        this.studentId = studentId;
        this.name = name;
        this.roles = roles == null ? List.of() : List.copyOf(roles);
        this.permissions = permissions == null ? List.of() : List.copyOf(permissions);
        this.scope = scope;
        this.sceneId = sceneId;
    }

    /** 账号所属场景；管理员跨场景时为 null。 */
    public String getSceneId() {
        return sceneId;
    }

    public long getUserId() {
        return userId;
    }

    public String getAccount() {
        return account;
    }

    /** 学号；未绑定学号的账号返回 null（不做任何回退推断）。 */
    public Long getStudentId() {
        return studentId;
    }

    public String getName() {
        return name;
    }

    public List<String> getRoles() {
        return roles;
    }

    public List<String> getPermissions() {
        return permissions;
    }

    public DataScope getScope() {
        return scope;
    }

    public boolean hasRole(String roleCode) {
        return roles.stream().anyMatch(r -> r.equalsIgnoreCase(roleCode));
    }

    public boolean hasPermission(String permissionCode) {
        return permissions.contains(permissionCode);
    }

    /** 供 Spring Security 组装 authorities：{@code ROLE_*} + 权限点。 */
    public List<String> toAuthorities() {
        Set<String> authorities = new LinkedHashSet<>();
        roles.forEach(r -> authorities.add("ROLE_" + r.toUpperCase(Locale.ROOT)));
        authorities.addAll(permissions);
        return Collections.unmodifiableList(new ArrayList<>(authorities));
    }

    @Override
    public String toString() {
        return "UserPrincipal{userId=" + userId + ", account='" + account + "', studentId=" + studentId
                + ", roles=" + roles + ", perms=" + permissions.size() + ", scope=" + scope + '}';
    }
}
