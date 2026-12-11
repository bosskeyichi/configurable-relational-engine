package com.campus.graph.config;

import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 按场景路由结果库（algo_result / community_label / graph_sync_log 等）。
 *
 * <h3>为什么需要</h3>
 * 三场景分开后，校园的算法结果只该落在校园那一份库里。改造前是同一张表靠
 * {@code scene_id} 列区分，查漏一次 WHERE 就串；现在物理分库，路由错了会直接
 * 查不到表（启动期就暴露），而不是安静地返回别人的数据。
 *
 * <h3>为什么默认关闭</h3>
 * {@code campus.scene-datasource.enabled} 默认 false。没配分库的环境（单测、
 * 单机演示）走 Boot 自动装配的单数据源，行为与改造前完全一致——分库是可选能力，
 * 不该让所有人先改配置才能跑起来。
 *
 * <h3>为什么用 HikariDataSource 而不是 DataSourceBuilder</h3>
 * 需要给每个场景独立设连接池上限。三个库共用默认池会让 Hikari 各自开满，
 * 总连接数变成三倍，PG 的 max_connections 很容易被占满。
 */
@Configuration
@ConditionalOnProperty(name = "campus.scene-datasource.enabled", havingValue = "true")
public class SceneDataSourceConfig {

    private static final Logger log = LoggerFactory.getLogger(SceneDataSourceConfig.class);

    @Bean
    @Primary
    public DataSource dataSource(
            @Value("${campus.scene-datasource.username:${PG_USER:postgres}}") String user,
            @Value("${campus.scene-datasource.password:${PG_PASSWORD:}}") String password,
            @Value("${campus.scene-datasource.pool-size:8}") int poolSize,
            @Value("${campus.scene-datasource.urls.campus:}") String campusUrl,
            @Value("${campus.scene-datasource.urls.enterprise:}") String enterpriseUrl,
            @Value("${campus.scene-datasource.urls.hospital:}") String hospitalUrl) {

        Map<Object, Object> targets = new LinkedHashMap<>();
        targets.put("campus", build(campusUrl, user, password, poolSize));
        targets.put("enterprise", build(enterpriseUrl, user, password, poolSize));
        targets.put("hospital", build(hospitalUrl, user, password, poolSize));

        SceneRoutingDataSource routing = new SceneRoutingDataSource();
        routing.setTargetDataSources(targets);
        // 默认库必须显式给：缺少 key 时 AbstractRoutingDataSource 会抛
        // IllegalStateException，而那个错的起点很难从堆栈看出来
        routing.setDefaultTargetDataSource(targets.get("campus"));
        routing.afterPropertiesSet();
        log.info("结果库按场景路由：campus/enterprise/hospital 三套连接池各 {} 条上限", poolSize);
        return routing;
    }

    private static DataSource build(String url, String user, String password, int poolSize) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(url);
        ds.setUsername(user);
        ds.setPassword(password);
        ds.setDriverClassName("org.postgresql.Driver");
        ds.setMaximumPoolSize(poolSize);
        ds.setMinimumIdle(1);
        ds.setConnectionTimeout(5000);
        ds.setPoolName("scene-" + Math.abs(url.hashCode()));
        return ds;
    }
}
