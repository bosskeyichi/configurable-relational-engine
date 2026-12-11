package com.campus.graph.engine;

import java.util.function.Supplier;

/**
 * 当前请求的租户上下文。
 *
 * <p>用 ThreadLocal 而不是给每个 DAO 方法加 tenantId 参数：现有 globalId/parseId/findSubgraph/
 * upsertNode 的调用点二十多个，逐个加参数要改全部签名，而且漏传一处就是串数据——
 * 这类错误不报错，只会把 A 的数据写进 B。上下文传递把"漏传"变成"上下文没设置"的显式异常。
 *
 * <p>ThreadLocal 的风险要一起处理：请求线程复用，不清理会把租户串到下一个请求。
 * 因此 {@code TenantFilter} 必须 finally 调 {@link #clear()}。
 *
 * <p><b>两档读取，刻意分开</b>：
 * <ul>
 *   <li>{@link #get()} —— 未设置即抛。数据范围判定、审计条件、写入断言一律走这档，
 *       "忘了设租户"必须当场失败；</li>
 *   <li>{@link #currentOrDefault()} —— 未设置按 default 处理。只给图 id 拼装用。
 *       理由：默认租户的图 id 必须与改造前逐字节相同（{@code S:1}），
 *       单测与离线脚本直接调 {@code globalId} 时不该被迫先造一个请求上下文。</li>
 * </ul>
 * 把两者混成一个会让其中一边失去意义：要么"忘了设租户"静默落到默认租户，
 * 要么所有既有调用点为了不抛异常而各自兜底。
 */
public final class TenantContext {

    /** 默认租户。不带 X-Tenant-Id 的请求按它处理，与改造前一致。 */
    public static final String DEFAULT = "default";

    /** 租户 id 字符集：小写字母开头，后续允许小写字母、数字、下划线、连字符，最长 32。 */
    private static final java.util.regex.Pattern VALID = java.util.regex.Pattern.compile("^[a-z][a-z0-9_-]{0,31}$");

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private TenantContext() {
    }

    /** 租户 id 是否合法。非法 id 要在入口就拒，不能带进图 id。 */
    public static boolean isValid(String tenantId) {
        return tenantId != null && VALID.matcher(tenantId).matches();
    }

    /** 设置当前租户。非法 id 直接拒绝，避免把脏值拼进图 id。 */
    public static void set(String tenantId) {
        if (!isValid(tenantId)) {
            throw new IllegalArgumentException("租户 id 非法：" + tenantId);
        }
        CURRENT.set(tenantId);
    }

    /** 当前租户；未设置直接抛异常。数据范围判定与审计条件走这一档。 */
    public static String get() {
        String tenant = CURRENT.get();
        if (tenant == null) {
            throw new IllegalStateException("租户上下文未设置：数据访问必须显式指定租户，不能按默认租户兜底");
        }
        return tenant;
    }

    /** 当前租户；未设置按 default 处理。仅供图 id 拼装，保证默认租户逐字节不变。 */
    public static String currentOrDefault() {
        String tenant = CURRENT.get();
        return tenant == null ? DEFAULT : tenant;
    }

    /** 是否处于默认租户（含未设置）。default 不产生任何前缀。 */
    public static boolean isDefault() {
        return DEFAULT.equals(currentOrDefault());
    }

    /** 清理。请求结束必须调用，否则线程复用会把租户带到下一个请求。 */
    public static void clear() {
        CURRENT.remove();
    }

    /**
     * 在指定租户下执行。给启动期与后台任务用：这些地方没有请求头，
     * 必须显式声明作用域，不能依赖"未设置"这种状态。
     *
     * <p>作用域结束恢复进入前的租户（而不是直接清空），嵌套调用才不会把外层租户弄丢。
     */
    public static void runAs(String tenantId, Runnable action) {
        withTenant(tenantId, () -> {
            action.run();
            return null;
        });
    }

    /** {@link #runAs} 的带返回值版本。 */
    public static <T> T callAs(String tenantId, Supplier<T> action) {
        return withTenant(tenantId, action);
    }

    private static <T> T withTenant(String tenantId, Supplier<T> action) {
        if (!isValid(tenantId)) {
            throw new IllegalArgumentException("租户 id 非法：" + tenantId);
        }
        String previous = CURRENT.get();
        CURRENT.set(tenantId);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }
}
