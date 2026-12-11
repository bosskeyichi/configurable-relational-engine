package com.campus.analytics.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 「指标异动归因」的只读数据源：预警事件在 campus_realtime_*。
 *
 * <h3>为什么按场景建三套连接，而不是用路由数据源</h3>
 * 路由数据源依赖 ThreadLocal（{@code SceneContext}），而它是否被设置取决于
 * 过滤器链的执行顺序。实测过一个版本：三家场景返回完全相同的归因数——
 * 说明 ThreadLocal 没生效，请求全部落到了默认库。
 *
 * <p>这里改成显式选择：调用方从请求头拿到场景，直接取对应的 JdbcTemplate。
 * 少一层隐式状态，错的时候立刻看得出来（查到的是自己那份，不会静默借用别人的）。
 *
 * <h3>为什么是只读</h3>
 * 本服务是聚合方（架构 §2.2 的 Out 边界），只读上游不写。连接级 readOnly 在
 * 数据库端拒绝写操作，比注释约定可靠。
 */
@Configuration
public class AttributionDataSourceConfig {

    /* 这里不再声明 DataSourceProperties 类型的 bean。
     *
     * 一旦容器里出现第二个 DataSourceProperties，Spring Boot 的
     * DataSourceConfiguration$Hikari 会报「required a single bean, but 2 were found」，
     * 整个服务起不来。归因连接需要的三个值直接用 @Value 从同一段配置读，
     * 不占类型空间。 */

    /**
     * 按场景分组的 JdbcTemplate。
     *
     * <p>键是场景 id；URL 由基础 URL 里的 {@code campus_realtime_campus} 替换得到，
     * 这样配置里只写一份地址，分库命名约定集中在一处。
     */
    /**
     * 业务库只读连接：消费额 / 就诊量 / 入职人数这类指标在 campus_data_{scene}。
     *
     * <p>与预警库分开一个 router 而不是塞进同一个：两类指标的表不在同一个库，
     * 混在一起会让「换库」这件事藏进 SQL 字符串里，出错时看不出连的是哪。
     */
    @Bean
    public AttributionJdbcRouter attributionBizJdbcRouter(
            @Value("${campus.analytics.attribution-datasource.biz-url:}") String baseBizUrl,
            @Value("${campus.analytics.attribution-datasource.username:${PG_USER:postgres}}") String user,
            @Value("${campus.analytics.attribution-datasource.password:${PG_PASSWORD:}}") String password,
            @Value("${campus.analytics.attribution-datasource.pool-size:4}") int poolSize) {

        Map<String, org.springframework.jdbc.core.JdbcTemplate> out = new LinkedHashMap<>();
        for (String scene : new String[]{"campus", "enterprise", "hospital"}) {
            // 业务库命名：campus_data_{scene}；校园的 ODS 表在 campus_data_campus
            String url = baseBizUrl.replace("campus_data_campus", "campus_data_" + scene);
            out.put(scene, template(hikari(url, user, password, poolSize)));
        }
        return new AttributionJdbcRouter(out);
    }

    @Bean
    public AttributionJdbcRouter attributionJdbcRouter(
            @Value("${campus.analytics.attribution-datasource.url:}") String baseUrl,
            @Value("${campus.analytics.attribution-datasource.username:${PG_USER:postgres}}") String user,
            @Value("${campus.analytics.attribution-datasource.password:${PG_PASSWORD:}}") String password,
            @Value("${campus.analytics.attribution-datasource.pool-size:4}") int poolSize) {

        Map<String, org.springframework.jdbc.core.JdbcTemplate> out = new LinkedHashMap<>();
        for (String scene : new String[]{"campus", "enterprise", "hospital"}) {
            String url = baseUrl.replace("campus_realtime_campus", "campus_realtime_" + scene);
            out.put(scene, template(hikari(url, user, password, poolSize)));
        }
        return new AttributionJdbcRouter(out);
    }

    private static org.springframework.jdbc.core.JdbcTemplate template(DataSource ds) {
        var t = new org.springframework.jdbc.core.JdbcTemplate(ds);
        t.setQueryTimeout(8);
        // 只读由连接池的 readOnly 保证（JdbcTemplate 没有 setReadOnly）
        return t;
    }

    private static DataSource hikari(String url, String user, String pw, int poolSize) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(url);
        ds.setUsername(user);
        ds.setPassword(pw);
        ds.setDriverClassName("org.postgresql.Driver");
        ds.setMaximumPoolSize(poolSize);
        ds.setMinimumIdle(1);
        ds.setConnectionTimeout(3000);
        ds.setReadOnly(true);
        ds.setPoolName("attr-" + Math.abs(String.valueOf(url).hashCode()));
        return ds;
    }
}
