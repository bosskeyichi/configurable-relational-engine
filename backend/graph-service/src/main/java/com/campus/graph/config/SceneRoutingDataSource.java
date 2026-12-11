package com.campus.graph.config;

import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

/**
 * 按 {@link SceneDbContext} 路由结果库。
 *
 * <h3>为什么用路由数据源</h3>
 * 备选方案是在每个 DAO 里判断场景再选 JdbcTemplate。那样一处写错就查错库，
 * 而且新增场景要改所有 DAO。路由数据源把「选库」收敛到一处，DAO 与 SQL 一行不改。
 *
 * <h3>为什么没有兜底回落</h3>
 * 明确要求三场景各自独立不能出错。找不到对应库时宁可让请求失败，
 * 也不要静默回落到默认库——那正是串数据的来源。
 */
public class SceneRoutingDataSource extends AbstractRoutingDataSource {

    @Override
    protected Object determineCurrentLookupKey() {
        return SceneDbContext.shard();
    }
}
