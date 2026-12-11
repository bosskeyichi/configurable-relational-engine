package com.campus.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * API 网关（:8080）：路由转发、跨域、全局 JWT 鉴权（L1 路径级）、Sentinel 限流熔断、TraceId 注入。
 *
 * <p>不做业务逻辑、不查业务库、不做数据范围过滤（架构设计 §2.2）。
 */
@SpringBootApplication
@EnableDiscoveryClient
@ConfigurationPropertiesScan
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
