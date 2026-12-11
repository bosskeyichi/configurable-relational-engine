package com.campus.common.constant;

/**
 * 网关向下游注入的身份头（API 契约 §0.4，冻结）。业务服务只信任这些头，不重复解析 JWT。
 *
 * <p>{@code X-User-Perms} 为契约头的必要超集（权限点级校验 L2 需要权限点集合），已在
 * services/README.md 登记为待 docs 归档的 CC-002。
 */
public final class HeaderNames {

    public static final String AUTHORIZATION = "Authorization";

    public static final String BEARER_PREFIX = "Bearer ";

    public static final String USER_ID = "X-User-Id";
    public static final String USER_ACCOUNT = "X-User-Account";
    public static final String USER_NAME = "X-User-Name";
    /**
     * 学生业务主键（学号），账号表里显式登记后才注入。
     *
     * <p>与 {@code X-User-Account} 是两个不同的东西：account 是登录名，学号是业务主键，
     * 两者曾经被当成同一个（A-03），导致非学号 account 的账号查不到画像。
     * 未绑定学号时网关不写这个头，下游按 40002 处理。
     */
    public static final String USER_STUDENT_ID = "X-User-Student-Id";
    /** 逗号分隔的角色码，如 {@code STUDENT}、{@code TEACHER,ADMIN}。 */
    public static final String USER_ROLES = "X-User-Roles";
    /** 逗号分隔的权限点，如 {@code user:profile:read,ai:nl2sql:use}。 */
    public static final String USER_PERMS = "X-User-Perms";
    /** {@code ALL | COLLEGE:12 | CLASS:301 | SELF}。 */
    public static final String USER_SCOPE = "X-User-Scope";
    /**
     * 账号所属场景（campus / enterprise / hospital）。
     *
     * <p>下游按它过滤数据：图数据、算法结果、学生档案都按场景分库分表存，
     * 用「请求者所属场景」而不是「全局当前场景」，否则企业账号会读到校园的课程榜。
     * 管理员跨场景作业时不带这个头，下游回落到全局当前场景。
     */
    public static final String USER_SCENE_ID = "X-User-Scene";
    public static final String TRACE_ID = "X-Trace-Id";

    private HeaderNames() {
    }
}
