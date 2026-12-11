package com.campus.realtime.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;

/**
 * 画像宽表的只读数据源（{@code campus_user.student_portrait}）。
 *
 * <p>为什么单独一条连接而不是复用主库：主库是 {@code campus_realtime}，
 * 跨库查询在这里是"两个库名"的事，在别处是"两个服务边界"的事。
 * 单独一条只读连接把这件事显式化：评分只读画像，写权限一点都不给它。
 *
 * <p>为什么不让它成为 {@code @Primary}：主 {@link JdbcTemplate} 已由 Boot 自动装配指向
 * 本服务自己的库，预警读写必须继续走那条；这里用限定名注入，避免两个 JdbcTemplate
 * 被悄悄换位（换位后预警会写进画像库，或者评分读到空表）。
 */
@Configuration
public class PortraitDataSourceConfig {


    /**
     * 主数据源显式标记 @Primary。
     *
     * <p>为什么必须加：本类一旦声明了第二个 DataSource Bean（画像只读源），
     * Spring Boot 的 DataSourceAutoConfiguration 就退让、不再自动装配主数据源；
     * 而 WarningRepository / WarningRuleRepository 等是无 @Qualifier 的 JdbcTemplate 注入，
     * 结果拿到的是画像源（campus_user），查 warning_event 必然报「关系不存在」，
     * 500 一路传到前端。这不是配置问题，是 Bean 装配顺序问题。
     */
    /**
     * 主数据源（campus_realtime）。
     *
     * <p>为什么不注入 DataSourceProperties：本类已声明 portraitDataSourceProperties，
     * 容器里会有两个同类型 Bean，按类型注入必然歧义（实测报 required a single bean, but 2 were found）。
     * 这里直接从 Environment 读 spring.datasource.* 自己构造，绕开类型歧义。
     */
    @Bean
    @Primary
    public DataSource dataSource(org.springframework.core.env.Environment env) {
        /* 分库开关：开启时返回按场景路由的数据源，关闭时返回原来的单库。
         *
         * 为什么合并在本方法里而不是另开一个 @Configuration：本类已经声明了
         * {@code dataSource} 这个 bean 名，另开一个同名 bean 会在启动期报
         * "could not be registered. A bean with that name has already been defined"。
         * 两个 @Primary 同类型也会冲突。合并成一个方法后，bean 名、@Primary、
         * 装配顺序都与改造前完全一致，只是内部多了一个分支。
         *
         * 三场景预警/入馆/指标各写自己的库：校园的学业预警不会出现在企业/医院，
         * 漏写 WHERE 也不会串（跨库读表直接报 relation does not exist）。 */
        if (Boolean.parseBoolean(env.getProperty("campus.scene-datasource.enabled", "false"))) {
            String user = env.getProperty("campus.scene-datasource.username",
                    env.getProperty("spring.datasource.username", "postgres"));
            String pw = env.getProperty("campus.scene-datasource.password",
                    env.getProperty("spring.datasource.password", ""));
            int pool = Integer.parseInt(env.getProperty("campus.scene-datasource.pool-size", "6"));
            java.util.Map<Object, Object> targets = new java.util.LinkedHashMap<>();
            targets.put("campus", hikari(env.getProperty("campus.scene-datasource.urls.campus"), user, pw, pool));
            targets.put("enterprise", hikari(env.getProperty("campus.scene-datasource.urls.enterprise"), user, pw, pool));
            targets.put("hospital", hikari(env.getProperty("campus.scene-datasource.urls.hospital"), user, pw, pool));
            com.campus.common.scene.SceneRoutingDataSource routing =
                    new com.campus.common.scene.SceneRoutingDataSource();
            routing.setTargetDataSources(targets);
            routing.setDefaultTargetDataSource(targets.get("campus"));
            routing.afterPropertiesSet();
            org.slf4j.LoggerFactory.getLogger(PortraitDataSourceConfig.class)
                    .info("实时库按场景路由：三套连接池各 {} 条上限", pool);
            return routing;
        }
        org.springframework.boot.jdbc.DataSourceBuilder<?> builder =
                org.springframework.boot.jdbc.DataSourceBuilder.create();
        String url = env.getProperty("spring.datasource.url");
        String username = env.getProperty("spring.datasource.username");
        String password = env.getProperty("spring.datasource.password");
        String driver = env.getProperty("spring.datasource.driver-class-name", "org.postgresql.Driver");
        return builder.url(url).username(username).password(password).driverClassName(driver).build();
    }

    /** 单场景连接池。三套共用默认池会让总连接数是单库时的三倍，所以要各自设上限。 */
    private static DataSource hikari(String url, String user, String pw, int poolSize) {
        com.zaxxer.hikari.HikariDataSource ds = new com.zaxxer.hikari.HikariDataSource();
        ds.setJdbcUrl(url);
        ds.setUsername(user);
        ds.setPassword(pw);
        ds.setDriverClassName("org.postgresql.Driver");
        ds.setMaximumPoolSize(poolSize);
        ds.setMinimumIdle(1);
        ds.setConnectionTimeout(5000);
        ds.setPoolName("rt-" + Math.abs(String.valueOf(url).hashCode()));
        return ds;
    }

    @Bean
    @Primary
    public JdbcTemplate jdbcTemplate(DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    @ConfigurationProperties("campus.realtime.portrait-datasource")
    public DataSourceProperties portraitDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    public DataSource portraitDataSource(
            @Qualifier("portraitDataSourceProperties") DataSourceProperties properties) {
        return properties.initializeDataSourceBuilder().build();
    }

    @Bean
    public JdbcTemplate portraitJdbcTemplate(@Qualifier("portraitDataSource") DataSource dataSource) {
        JdbcTemplate template = new JdbcTemplate(dataSource);
        // 超时压到 5s：风险评分是页面上的辅助信息，画像库卡住不能把整个接口拖到分钟级
        template.setQueryTimeout(5);
        return template;
    }
}
