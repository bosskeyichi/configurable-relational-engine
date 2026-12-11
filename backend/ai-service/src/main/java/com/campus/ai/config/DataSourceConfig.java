package com.campus.ai.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * 数据源配置 —— <b>ADR-10 L4「只读账号」的服务侧落点</b>。
 *
 * <p>两个 {@link DataSource}：</p>
 * <ul>
 *   <li>{@code dataSource}（主）：本服务自有库 {@code campus_ai} 的读写账号，用于审计日志落库；</li>
 *   <li>{@code readOnlyDataSource}：<b>仅 SELECT</b> 的只读账号，NL2SQL 与画像/周报取数一律走它。</li>
 * </ul>
 *
 * <p>H2 演示档无法真正限制权限，故以「独立连接 + 白名单 + 语句校验」三重保障；
 * 生产 MySQL 必须给只读账号只授 {@code SELECT} on 8 个视图（README 附建号 SQL）。</p>
 */
@Configuration
public class DataSourceConfig {

    @Bean
    @Primary
    @ConfigurationProperties("spring.datasource")
    public DataSourceProperties dataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    @Primary
    public DataSource dataSource() {
        return dataSourceProperties().initializeDataSourceBuilder().build();
    }

    /**
     * 图向量库（campus_graph）的数据源。
     *
     * <p>为什么单独一个而不是复用主库：{@code graph_node_embedding} 建在 campus_graph，
     * {@code evidence_unit} 建在 campus_ai。用主库连接写图表会报"关系不存在"，
     * 而这个错在只有单测的环境里看不到（单测不连真库）。
     */
    @Bean
    @ConfigurationProperties("campus.ai.graph-datasource")
    public DataSourceProperties graphDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    public DataSource graphDataSource() {
        return graphDataSourceProperties().initializeDataSourceBuilder().build();
    }

    @Bean
    @ConfigurationProperties("campus.ai.readonly-datasource")
    public DataSourceProperties readOnlyDataSourceProperties() {
        return new DataSourceProperties();
    }

    /**
     * 只读库按场景路由。
     *
     * <h3>为什么必须路由</h3>
     * NL2SQL 的白名单视图分场景建在不同的库：
     * <ul>
     *   <li>campus → campus_ai（demo_* 演示表驱动的 v_student_portrait 等）</li>
     *   <li>enterprise → campus_data_enterprise（ent_* 表驱动的 v_employee_profile 等）</li>
     *   <li>hospital → campus_data_hospital（hos_* 表驱动的 v_patient_profile 等）</li>
     * </ul>
     * 写死一个库时，另外两个场景每次提问都 42P01（relation does not exist），
     * 模型会「自我修正」重试一次仍失败，最后报「生成的 SQL 未通过安全校验」——
     * 看起来像模型能力问题，实际是查了不属于自己的库。
     *
     * <h3>为什么用路由数据源而不是三个 JdbcTemplate</h3>
     * Nl2sqlService 里有多处直接注入 readOnlyJdbcTemplate，
     * 改成按场景选模板要动每一处调用；路由数据源只换 bean 的定义，调用方零改动。
     */
    @Bean
    public DataSource readOnlyDataSource(
            org.springframework.core.env.Environment env) {
        var props = readOnlyDataSourceProperties();
        String baseUrl = props.getUrl();
        String user = props.getUsername();
        String password = props.getPassword();
        String driver = props.getDriverClassName();

        java.util.Map<Object, Object> targets = new java.util.LinkedHashMap<>();
        // 校园用 campus_ai（视图与 demo_* 表都在这里）
        targets.put("campus", hikari(baseUrl, user, password, driver, "ai-ro-campus"));
        // 企业/医院用各自的业务库（视图建在本地表上）
        targets.put("enterprise", hikari(rewriteDb(baseUrl, "campus_data_enterprise"), user, password, driver, "ai-ro-ent"));
        targets.put("hospital", hikari(rewriteDb(baseUrl, "campus_data_hospital"), user, password, driver, "ai-ro-hos"));

        com.campus.common.scene.SceneRoutingDataSource routing =
                new com.campus.common.scene.SceneRoutingDataSource();
        routing.setTargetDataSources(targets);
        routing.setDefaultTargetDataSource(targets.get("campus"));
        routing.afterPropertiesSet();
        return routing;
    }

    /** 把 JDBC URL 里的库名换成目标库；解析失败时原样返回（宁可报连接错，也不静默连错库）。 */
    private static String rewriteDb(String url, String db) {
        if (url == null) {
            return null;
        }
        int slash = url.lastIndexOf('/');
        int q = url.indexOf('?', slash);
        if (slash < 0) {
            return url;
        }
        return url.substring(0, slash + 1) + db + (q > 0 ? url.substring(q) : "");
    }

    private static DataSource hikari(String url, String user, String password,
                                     String driver, String poolName) {
        com.zaxxer.hikari.HikariDataSource ds = new com.zaxxer.hikari.HikariDataSource();
        ds.setJdbcUrl(url);
        ds.setUsername(user);
        ds.setPassword(password);
        ds.setDriverClassName(driver == null ? "org.postgresql.Driver" : driver);
        ds.setMaximumPoolSize(4);
        ds.setMinimumIdle(1);
        ds.setConnectionTimeout(5000);
        // 连接级只读：NL2SQL 生成的语句在数据库端就会被拒写
        ds.setReadOnly(true);
        ds.setPoolName(poolName);
        return ds;
    }

    @Bean
    @Primary
    public JdbcTemplate jdbcTemplate(@Qualifier("dataSource") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    /** NL2SQL 与画像/周报取数专用的只读 JdbcTemplate（L4 第 1 项：只读连接）。 */
    @Bean
    public JdbcTemplate readOnlyJdbcTemplate(@Qualifier("readOnlyDataSource") DataSource dataSource) {
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setQueryTimeout(15);
        return template;
    }
}
