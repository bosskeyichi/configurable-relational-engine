package com.campus.graph.dao;

import com.campus.graph.config.GraphProperties;
import jakarta.annotation.PreDestroy;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Config;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 按业务场景路由 Neo4j 驱动。
 *
 * <h3>为什么是「一个场景一个实例」而不是单库加过滤条件</h3>
 * 单库方案靠「查询时记得带上场景条件」来隔离，只要有一处漏写就会串数据，
 * 而这种错在单场景演示下完全看不出来。物理分成三个实例后，校园的查询连的
 * 就是校园那个库，它**没有能力**读到企业或医院的节点——隔离是结构性的，
 * 不依赖每个查询都写对。
 *
 * <h3>为什么不用多 database</h3>
 * 本项目跑的是 Neo4j Community 版，不支持 {@code CREATE DATABASE}（实测报
 * Unsupported）。分实例是这个版本下唯一的物理隔离手段。
 *
 * <h3>场景怎么定</h3>
 * 与结果查询口径一致，见 {@link #currentScene()}：优先取网关注入的
 * {@code X-User-Scene}（账号绑定场景），没有则回落到全局激活场景。
 * 管理员没有绑定，跟随全局。
 */
public class SceneGraphRouter {

    private static final Logger log = LoggerFactory.getLogger(SceneGraphRouter.class);

    /** 支持的业务场景。与 config/engine/scenes 下的配置一致。 */
    public static final Set<String> SCENES = Set.of("campus", "enterprise", "hospital");

    private final Map<String, Driver> drivers = new LinkedHashMap<>();
    /** 未配置独立实例时用的驱动（单实例部署，行为与改造前一致）。 */
    private final Driver fallback;

    public SceneGraphRouter(GraphProperties props) {
        GraphProperties.Neo4j cfg = props.getNeo4j();
        Map<String, String> sceneUris = cfg.getSceneUris();
        Driver shared = null;
        if (sceneUris == null || sceneUris.isEmpty()) {
            shared = build(cfg, cfg.getUri());
            this.fallback = shared;
            log.info("图存储按单实例运行 uri={}（未配置 graph.neo4j.scene-uris）", cfg.getUri());
            return;
        }
        for (String scene : SCENES) {
            String uri = sceneUris.get(scene);
            if (uri != null && !uri.isBlank()) {
                drivers.put(scene, build(cfg, uri));
            }
        }
        // 没配到独立实例的场景回落到主实例，避免「配了一半」直接不可用
        String defaultUri = sceneUris.getOrDefault("default", cfg.getUri());
        this.fallback = build(cfg, defaultUri);
        log.info("图存储按多实例运行：{}，回落 uri={}", drivers.keySet(), defaultUri);
    }

    private static Driver build(GraphProperties.Neo4j cfg, String uri) {
        return GraphDatabase.driver(uri, AuthTokens.basic(cfg.getUsername(), cfg.getPassword()),
                Config.builder()
                        .withMaxConnectionPoolSize(cfg.getMaxConnectionPoolSize())
                        .withConnectionAcquisitionTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                        .withConnectionTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                        .build());
    }

    /** 当前请求所属场景的驱动。 */
    public Driver driver() {
        return driverForScene(currentScene());
    }

    /**
     * 指定场景的驱动。
     *
     * @param scene 场景 id；未配置独立实例或场景未知时回落到主实例
     */
    public Driver driverForScene(String scene) {
        if (scene == null || scene.isBlank()) {
            return fallback;
        }
        Driver d = drivers.get(scene);
        return d != null ? d : fallback;
    }

    /**
     * 全部场景的驱动，供跨场景查询使用。
     *
     * <p>键是场景 id，值是驱动。跨场景对比要同时查三个库——
     * 分实例不等于砍掉跨场景能力，那是个产品卖点。
     */
    public Map<String, Driver> allDrivers() {
        if (drivers.isEmpty()) {
            // 单实例部署：只有一个库，跨场景查询的语义就是查它
            Map<String, Driver> only = new LinkedHashMap<>();
            only.put("default", fallback);
            return only;
        }
        return drivers;
    }

    /** 是否真的配了多实例。跨场景查询据此决定「分别查」还是「查同一个库」。 */
    public boolean isPerScene() {
        return !drivers.isEmpty();
    }

    /**
     * 当前请求的场景。
     *
     * <p>与 {@code GraphResultDao.currentScene()} 同一口径：优先请求头里的账号场景，
     * 再回落全局激活场景。写和读必须同源，否则会出现「按 A 场景写、按 B 场景查」。
     */
    public static String currentScene() {
        /* 显式指定优先：跨场景查询要在一次请求里分别连三个库，
         * 而 driver() 只认「当前请求场景」。用 ThreadLocal 做临时覆盖，
         * 比给 GraphStore 每个方法加一个 sceneId 参数改动面小得多，
         * 也不会漏改某个调用点。finally 必须还原，否则线程复用会把场景带到下一个请求。 */
        String override = SCENE_OVERRIDE.get();
        if (override != null) {
            return override;
        }
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes s) {
                String bound = s.getRequest().getHeader("X-User-Scene");
                if (bound != null && !bound.isBlank()) {
                    return bound;
                }
            }
        } catch (Throwable ignored) {
            // 定时任务、单测或无 web 上下文时没有请求
        }
        String s = com.campus.graph.engine.SceneRegistryHolder.currentSceneId();
        return s == null || s.isBlank() ? "default" : s;
    }

    /** 显式场景覆盖（跨场景查询用）。 */
    private static final ThreadLocal<String> SCENE_OVERRIDE = new ThreadLocal<>();

    /**
     * 在指定场景的上下文里执行一段逻辑。
     *
     * <p>跨场景查询用它逐个切换库：{@code inScene("hospital", () -> graphStore.findSubgraph(...))}
     * 会连医院的实例，而不是调用者自己所属的那个。
     *
     * <p>嵌套调用是安全的：内层结束后还原到外层设置的值，不会把场景留在 ThreadLocal 里。
     */
    public static <T> T inScene(String scene, java.util.function.Supplier<T> action) {
        String prev = SCENE_OVERRIDE.get();
        SCENE_OVERRIDE.set(scene);
        try {
            return action.get();
        } finally {
            if (prev == null) {
                SCENE_OVERRIDE.remove();
            } else {
                SCENE_OVERRIDE.set(prev);
            }
        }
    }

    @PreDestroy
    public void close() {
        if (fallback != null) {
            closeQuietly(fallback);
        }
        drivers.values().forEach(SceneGraphRouter::closeQuietly);
    }

    private static void closeQuietly(Driver d) {
        try {
            d.close();
        } catch (Exception e) {
            log.warn("关闭 Neo4j 驱动异常", e);
        }
    }
}
