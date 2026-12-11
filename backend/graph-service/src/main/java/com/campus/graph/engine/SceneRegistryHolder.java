package com.campus.graph.engine;

/**
 * 当前生效场景注册表的静态持有器。
 *
 * <p>为什么需要它：DAO 层（GraphResultDao）要按场景过滤算法结果，
 * 但 DAO 由 JdbcTemplate 直接装配、拿不到 Spring 注入的 GraphSceneTypes。
 * 若把场景作为参数一路透传，调用点遍布 AlgoService 的 8 处写入与 3 处查询，
 * 漏一处就退化成跨场景串数据。
 *
 * <p>只持有一个 volatile 引用，写入发生在装配期（GraphSceneTypes 初始化后），
 * 读发生在请求期。未装配时返回 null，调用方回落 default，不抛错。
 */
public final class SceneRegistryHolder {

    private static volatile SceneRegistry registry;

    private SceneRegistryHolder() {
    }

    public static void set(SceneRegistry reg) {
        registry = reg;
    }

    public static SceneRegistry get() {
        return registry;
    }

    /** 当前场景 id；未装配或未初始化时返回 null，由调用方决定回落值。 */
    public static String currentSceneId() {
        SceneRegistry reg = registry;
        if (reg == null) {
            return null;
        }
        try {
            SceneModel model = reg.active();
            return model == null ? null : model.sceneId();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
