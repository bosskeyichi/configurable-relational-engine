package com.campus.notify.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * 账号目录只读连接（campus_auth.sys_user）。
 *
 * <h3>为什么需要</h3>
 * 加好友要先能搜到人。账号在 campus_auth，本服务的库是 campus_notify，
 * 跨库查询在 PostgreSQL 里做不到（除非 dblink/外部表，那更重）。
 * 开一条只读连接是最小代价的做法，与 realtime-service 读画像视图、analytics 读预警同理。
 *
 * <h3>为什么只读</h3>
 * 好友关系写本服务自己的库；账号表只读。生产环境应给只读账号只授
 * {@code SELECT (id, account, name, scene_id, role_code)}。
 *
 * <h3>为什么 bean 名带 auth 前缀</h3>
 * 本服务已有主 JdbcTemplate。不区分名字的第二个 JdbcTemplate 会让
 * {@code @Autowired JdbcTemplate} 出现两个候选，启动即失败。
 */
@Configuration
public class AuthDirectoryDataSourceConfig {

    /**
     * 主数据源（campus_notify）。
     *
     * <p>必须显式声明：本类一旦出现第二个 DataSource，Spring Boot 的
     * {@code DataSourceAutoConfiguration} 就因 {@code @ConditionalOnMissingBean} 退让，
     * 主数据源不再自动创建。此时容器里只剩账号库这一条连接，
     * 所有 JdbcTemplate 查询都打到 campus_auth —— 报
     * {@code relation "direct_message" does not exist}，看起来像建表漏了，
     * 实际是连错了库。
     *
     * <p>用 Environment 而不是 DataSourceProperties：容器里再声明一个
     * DataSourceProperties 会让 Hikari 的自动配置报「required a single bean」。
     */
    @Bean
    @org.springframework.context.annotation.Primary
    public DataSource dataSource(Environment env) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(env.getRequiredProperty("spring.datasource.url"));
        ds.setUsername(env.getProperty("spring.datasource.username", "postgres"));
        ds.setPassword(env.getProperty("spring.datasource.password", ""));
        ds.setDriverClassName(env.getProperty("spring.datasource.driver-class-name",
                "org.postgresql.Driver"));
        ds.setMaximumPoolSize(Integer.parseInt(env.getProperty("campus.notify.pool-size", "8")));
        ds.setMinimumIdle(1);
        ds.setConnectionTimeout(5000);
        ds.setPoolName("notify");
        return ds;
    }

    /** 主 JdbcTemplate：私信、好友、通知都走它。 */
    @Bean
    @org.springframework.context.annotation.Primary
    public JdbcTemplate jdbcTemplate(
            @Qualifier("dataSource") DataSource dataSource) {
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setQueryTimeout(10);
        return template;
    }

    @Bean
    public DataSource authDirectoryDataSource(Environment env) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(env.getRequiredProperty("campus.notify.auth-datasource.url"));
        ds.setUsername(env.getProperty("campus.notify.auth-datasource.username", "postgres"));
        ds.setPassword(env.getProperty("campus.notify.auth-datasource.password", ""));
        ds.setDriverClassName(env.getProperty("campus.notify.auth-datasource.driver-class-name",
                "org.postgresql.Driver"));
        ds.setMaximumPoolSize(Integer.parseInt(env.getProperty("campus.notify.auth-datasource.pool-size", "3")));
        ds.setMinimumIdle(1);
        ds.setConnectionTimeout(3000);
        // 连接级只读：账号表不该被这个连接改写
        ds.setReadOnly(true);
        ds.setPoolName("notify-auth-ro");
        return ds;
    }

    @Bean
    public JdbcTemplate authDirectoryJdbcTemplate(
            @Qualifier("authDirectoryDataSource") DataSource dataSource) {
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setQueryTimeout(5);
        return template;
    }
}
