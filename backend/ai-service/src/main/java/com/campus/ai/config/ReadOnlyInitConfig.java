package com.campus.ai.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;

/**
 * 只读库初始化：把 {@code views-demo.sql}（8 个白名单视图 + 演示数据）灌进只读数据源。
 *
 * <p>生产环境请把 {@code campus.ai.readonly-init=false} 关掉，改用 MySQL 上已建好的 8 个视图 ——
 * 本类只为「无 MySQL 也能跑通演示与自动化测试」而存在。</p>
 */
@Configuration
public class ReadOnlyInitConfig {

    private static final Logger log = LoggerFactory.getLogger(ReadOnlyInitConfig.class);

    @Bean
    public ApplicationRunner readOnlyDataInitializer(@Qualifier("readOnlyDataSource") DataSource readOnlyDataSource) {
        return args -> {
            try {
                ResourceDatabasePopulator populator = new ResourceDatabasePopulator(
                        new ClassPathResource("views-demo.sql"));
                populator.setContinueOnError(true);
                populator.setSqlScriptEncoding("UTF-8");
                populator.execute(readOnlyDataSource);
                log.info("只读库演示视图已初始化（8 个白名单视图）");
            } catch (Exception e) {
                log.warn("只读库初始化失败（若已连接生产 MySQL 可忽略）: {}", e.getMessage());
            }
        };
    }
}
