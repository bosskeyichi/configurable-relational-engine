package com.campus.analytics;

import com.campus.analytics.config.AnalyticsProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 数据分析与大屏服务（端口 8089）。
 *
 * <p>职责边界：跨服务只读聚合 + 本服务库的导出任务记录，不直连任何其他服务的数据库。
 */
@SpringBootApplication
@EnableConfigurationProperties(AnalyticsProperties.class)
public class AnalyticsApplication {

    public static void main(String[] args) {
        SpringApplication.run(AnalyticsApplication.class, args);
    }
}
