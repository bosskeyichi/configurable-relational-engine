package com.campus.graph.config;

/**
 * 结果库路由用的场景上下文（ThreadLocal）。
 *
 * <h3>为什么这里有一份自己的实现，而不用 campus-common 的</h3>
 * graph-service 刻意不依赖 campus-common：那个模块带进 MyBatis-Plus 与整套
 * Spring MVC 自动配置，而本服务只用 JdbcTemplate + Neo4j 驱动。为一个
 * ThreadLocal 把整套依赖拉进来，会让「本服务只做图」这个边界失效。
 *
 * <p>同一取舍此前已经用过一次：结果查询读 {@code X-User-Scene} 用的是
 * RequestContextHolder 而不是 campus-common-web 的 UserContext。
 *
 * <h3>为什么必须 clear</h3>
 * Tomcat 线程复用。请求结束不清，下一个请求会继承上一个请求的场景，
 * 于是查了别人的库——不抛异常，只安静地返回错误数据。
 */
public final class SceneDbContext {

    /** 未设置时用的场景，与图服务的 default 口径一致。 */
    public static final String DEFAULT = "campus";

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private SceneDbContext() {
    }

    public static void set(String sceneId) {
        if (sceneId == null || sceneId.isBlank()) {
            CURRENT.remove();
        } else {
            CURRENT.set(sceneId.trim().toLowerCase(java.util.Locale.ROOT));
        }
    }

    /**
     * 分库键：非业务场景（service-errand 等）没有自己的库，归到 campus。
     *
     * <p>没有请求上下文时（定时算法任务、Kafka 消费）回落到「全局激活场景」，
     * 而不是固定 campus。定时任务跑 PageRank 时应该写进运维当前选中的那个场景的库，
     * 写死 campus 会让「切到企业再跑算法」的结果落进校园库——页面查企业库时是空的。
     */
    public static String shard() {
        String s = CURRENT.get();
        if (s == null || s.isBlank()) {
            s = com.campus.graph.engine.SceneRegistryHolder.currentSceneId();
        }
        if (s == null || s.isBlank()) {
            return DEFAULT;
        }
        String normalized = s.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case "campus", "enterprise", "hospital" -> normalized;
            default -> DEFAULT;
        };
    }

    public static void clear() {
        CURRENT.remove();
    }
}
