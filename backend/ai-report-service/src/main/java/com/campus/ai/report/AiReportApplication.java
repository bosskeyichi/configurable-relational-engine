package com.campus.ai.report;

import com.campus.ai.config.AiProperties;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * AI 报告服务入口。
 *
 * <p>{@code scanBasePackages} 指向 {@code com.campus.ai}：共用底座
 * （campus-ai-common）里的统一响应、异常处理、LLM 客户端都在这个包下，
 * 只扫本模块的 {@code com.campus.ai.report} 会拿不到它们——
 * 表现是接口返回 500 且没有统一错误体，排查时容易误判成业务错误。
 *
 * <p>数据源与 JdbcTemplate 直接在这里声明，不放到单独的配置类：
 * 实测单独配置类在本模块的扫描路径下没有生效（PortraitRepository 注入
 * JdbcTemplate 时「找不到 bean」），而写在启动类里是确定的。
 * 一个只服务本服务的 6 行配置，没必要为它多一层文件。
 */
@SpringBootApplication
@ComponentScan(basePackages = "com.campus.ai")
/* AiProperties 只带 @ConfigurationProperties，本身不是 bean，必须显式启用。
 * 漏掉的话 ModelRouter 注入失败，而报错以「找不到某个下游 bean」的形式出现，
 * 不容易一眼看出是配置类的锅。ai-service 在它的启动类上做了同样的事。 */
@EnableConfigurationProperties(AiProperties.class)
public class AiReportApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiReportApplication.class, args);
    }

    /**
     * 报告服务的数据源：campus_ai（读画像宽表、写报告记录）。
     *
     * <p>不用 @Value 注解参数：容器里同时存在多个配置来源时，注解式的缺失
     * 会在启动期抛 IllegalArgumentException 而不是给出可读提示。用 Environment
     * 显式取值并给出默认，缺配置时失败点更明确。
     */
    @Bean
    @org.springframework.context.annotation.Primary
    public DataSource dataSource(Environment env) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(env.getRequiredProperty("spring.datasource.url"));
        ds.setUsername(env.getProperty("spring.datasource.username", "postgres"));
        ds.setPassword(env.getProperty("spring.datasource.password", ""));
        ds.setDriverClassName(env.getProperty("spring.datasource.driver-class-name", "org.postgresql.Driver"));
        ds.setMaximumPoolSize(Integer.parseInt(env.getProperty("campus.ai.report.pool-size", "6")));
        ds.setMinimumIdle(1);
        ds.setConnectionTimeout(5000);
        ds.setPoolName("ai-report");
        return ds;
    }

    /**
     * 只读数据源：画像视图 {@code v_student_portrait} 在业务库，不在 campus_ai。
     *
     * <p>为什么必须单独一条连接：画像报表只读业务库的宽表视图，
     * 用主库连接查会报「关系不存在」。ADR-10 L4 要求画像/周报取数走只读账号，
     * 生产环境应只授 {@code SELECT} 给这几个视图。
     */
    @Bean
    public DataSource readOnlyDataSource(Environment env) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(env.getRequiredProperty("campus.ai.readonly-datasource.url"));
        ds.setUsername(env.getProperty("campus.ai.readonly-datasource.username", "postgres"));
        ds.setPassword(env.getProperty("campus.ai.readonly-datasource.password", ""));
        ds.setDriverClassName(env.getProperty("campus.ai.readonly-datasource.driver-class-name",
                "org.postgresql.Driver"));
        ds.setMaximumPoolSize(Integer.parseInt(env.getProperty("campus.ai.report.readonly-pool-size", "4")));
        ds.setMinimumIdle(1);
        ds.setConnectionTimeout(5000);
        // 连接级只读：数据库端拒绝写操作，比注释约定可靠
        ds.setReadOnly(true);
        ds.setPoolName("ai-report-ro");
        return ds;
    }

    /**
     * 写连接：报告记录表 {@code portrait_report} 在 campus_ai。
     *
     * <p>必须标 {@code @Primary}：容器里有两条 DataSource，不加会报
     * 「required a single bean, but 2 were found」。
     */
    @Bean
    @org.springframework.context.annotation.Primary
    public JdbcTemplate jdbcTemplate(DataSource dataSource) {
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setQueryTimeout(15);
        return template;
    }

    /**
     * 只读模板：PortraitRepository 的 {@code readOnlyJdbcTemplate} 限定名指向它。
     *
     * <p>这条 bean 名是被写死的契约——PortraitRepository 的构造器上有
     * {@code @Qualifier("readOnlyJdbcTemplate")}。改名会立刻让报告服务起不来。
     */
    @Bean
    public JdbcTemplate readOnlyJdbcTemplate(
            @org.springframework.beans.factory.annotation.Qualifier("readOnlyDataSource") DataSource dataSource) {
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setQueryTimeout(15);
        return template;
    }
}
