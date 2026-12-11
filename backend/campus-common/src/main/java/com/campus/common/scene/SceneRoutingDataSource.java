package com.campus.common.scene;

import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

/**
 * 按 {@link SceneContext} 路由到不同的数据源。
 *
 * <h3>为什么用路由数据源而不是每处注入三个 JdbcTemplate</h3>
 * 后者要在每个 DAO 里写 {@code if (scene.equals("enterprise")) ... } }，
 * 一处写错就查错库，而且新加一个场景要改所有 DAO。路由数据源把「选库」
 * 收敛到一处：DAO 写法完全不变，SQL 一行不改。
 *
 * <h3>为什么键是「分库场景」而不是原始场景</h3>
 * 非业务场景（service-errand、location-service）没有自己的库，
 * 归到 campus；{@link SceneContext#shard()} 统一这层映射，
 * 避免路由层到处判空。
 *
 * <h3>为什么没有「回落到主库」的兜底</h3>
 * 明确要求「三场景各自独立一定不能出错」。找不到对应数据源时宁可抛异常
 * （启动期配置错误立刻暴露），也不要静默回落到某个默认库——那正是串数据的来源。
 * 单库部署（未配置分库）由 {@link #isEnabled()} 判断后直接用主数据源，
 * 不经过本类。
 */
public class SceneRoutingDataSource extends AbstractRoutingDataSource {

    /** 当前场景的分库键。 */
    @Override
    protected Object determineCurrentLookupKey() {
        return SceneContext.shard();
    }
}
