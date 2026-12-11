package com.campus.data.config;

import com.campus.common.scene.SceneRoutingDataSource;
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
 * 业务数据（ODS / 企业 / 医院表）按场景路由。
 *
 * <h3>为什么这里最该分</h3>
 * 本服务承载 ods_*（校园）、ent_*（企业）、hos_*（医院）三类表。改造前它们在同一个
 * campus_data 里，一个场景的查询理论上能读到另一个场景的表——只是恰好表名前缀不同。
 * 分库后连的是各自的库，跨库读表会直接报「relation does not exist」。
 *
 * <h3>为什么默认关闭</h3>
 * {@code campus.scene-datasource.enabled} 默认 false。未配置分库的环境（单测、
 * 单机演示）走 Boot 自动装配的单库，行为与改造前一致。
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
        routing.setDefaultTargetDataSource(targets.get("campus"));
        routing.afterPropertiesSet();
        log.info("业务库按场景路由：三套连接池各 {} 条上限", poolSize);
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
        ds.setPoolName("data-" + Math.abs(url.hashCode()));
        return ds;
    }
}
