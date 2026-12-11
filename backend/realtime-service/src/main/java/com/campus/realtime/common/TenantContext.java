package com.campus.realtime.common;

/**
 * 当前请求的租户上下文（realtime-service 侧）。
 *
 * <p>为什么不复用 graph-service 的 {@code TenantContext}：两个服务独立部署、独立打包，
 * 共享一个类就要引出一个公共模块的依赖；而这里的用法只有两处（写告警带租户、查询按租户过滤），
 * 引一层公共模块换来的复用不足以抵偿部署耦合。
 *
 * <p>为什么是 ThreadLocal 而不是给每个 DAO 方法加参数：{@code WarningRepository} 的
 * insertIgnore/page/count 有六七个调用点，逐个加参数要改全部签名，漏传一处就是串数据；
 * 上下文把"漏传"变成"上下文没设置"的显式异常。
 *
 * <p>两档读取与 graph-service 保持同一口径：
 * <ul>
 *   <li>{@link #get()} —— 未设置即抛，查询与写入一律走这档；</li>
 *   <li>{@link #currentOrDefault()} —— 未设置按 default，只给"必须有个值"的兜底场景用
 *       （定时任务、启动期回填）。</li>
 * </ul>
 */
public final class TenantContext {

    /** 默认租户。不带 X-Tenant-Id 的请求按它处理，与改造前一致。 */
    public static final String DEFAULT = "default";

    private static final java.util.regex.Pattern VALID =
            java.util.regex.Pattern.compile("^[a-z][a-z0-9_-]{0,31}$");

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private TenantContext() {
    }

    public static boolean isValid(String tenantId) {
        return tenantId != null && VALID.matcher(tenantId).matches();
    }

    public static void set(String tenantId) {
        if (!isValid(tenantId)) {
            throw new IllegalArgumentException("租户 id 非法：" + tenantId);
        }
        CURRENT.set(tenantId);
    }

    /** 当前租户；未设置直接抛。查询与写入走这一档，"忘了设租户"必须当场失败。 */
    public static String get() {
        String tenant = CURRENT.get();
        if (tenant == null) {
            throw new IllegalStateException("租户上下文未设置：告警读写必须显式指定租户，不能按默认租户兜底");
        }
        return tenant;
    }

    /** 当前租户；未设置按 default。仅供后台任务与启动期回填。 */
    public static String currentOrDefault() {
        String tenant = CURRENT.get();
        return tenant == null ? DEFAULT : tenant;
    }

    public static void clear() {
        CURRENT.remove();
    }

    /** 在指定租户下执行；结束恢复进入前的状态（嵌套调用不丢外层租户）。 */
    public static void runAs(String tenantId, Runnable action) {
        callAs(tenantId, () -> {
            action.run();
            return null;
        });
    }

    public static <T> T callAs(String tenantId, java.util.function.Supplier<T> action) {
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
