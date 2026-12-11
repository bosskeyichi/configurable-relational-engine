package com.campus.common.scene;

/**
 * 请求级场景上下文（ThreadLocal）。
 *
 * <h3>为什么需要它</h3>
 * 三场景分库后，DAO 要知道「这次查询该连哪个库」。把场景逐层传参要改所有方法签名，
 * 而真正需要它的只有数据源路由这一处——用 ThreadLocal 把「当前请求的场景」
 * 变成隐式上下文，路由层读它即可。
 *
 * <h3>为什么必须显式 clear</h3>
 * Tomcat 线程是复用的。请求结束时不清，下一个请求（可能是别的场景）会继承上一个
 * 请求的场景，于是查了别人的库——这种错不会抛异常，只会安静地返回错误数据。
 * 所以 {@link #clear()} 必须在 finally 里调用，与 {@code UserContext} 同一处理方式。
 *
 * <h3>与 X-User-Scene 的关系</h3>
 * 值来自网关注入的 {@code X-User-Scene}（普通账号=账号绑定场景，管理员=当前激活场景）。
 * 这里是它在服务内的载体，不重新推导。
 */
public final class SceneContext {

    /** 未设置时用的场景。与图服务的 default 口径一致。 */
    public static final String DEFAULT = "campus";

    /** 支持分库的业务场景。基础设施库（auth/notify/file）不参与。 */
    public static final java.util.Set<String> SHARDED_SCENES =
            java.util.Set.of("campus", "enterprise", "hospital");

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private SceneContext() {
    }

    public static void set(String sceneId) {
        if (sceneId == null || sceneId.isBlank()) {
            CURRENT.remove();
        } else {
            CURRENT.set(sceneId.trim().toLowerCase(java.util.Locale.ROOT));
        }
    }

    /** 当前场景；未设置时为 {@link #DEFAULT}。 */
    public static String get() {
        String s = CURRENT.get();
        return s == null || s.isBlank() ? DEFAULT : s;
    }

    /** 当前场景是否参与分库；不参与的场景（如 service-errand）由调用方回落到 campus。 */
    public static boolean isSharded() {
        return SHARDED_SCENES.contains(get());
    }

    /** 分库用的场景键：非分库场景一律归到 campus，避免查到不存在的库。 */
    public static String shard() {
        String s = get();
        return SHARDED_SCENES.contains(s) ? s : DEFAULT;
    }

    public static void clear() {
        CURRENT.remove();
    }
}
