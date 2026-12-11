package com.campus.user;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * 用户与画像服务（:8082）：资料、画像查询、标签、社交推荐（只读图）、行为日志 Kafka 上报。
 *
 * <p>ADR-07：本服务<b>不写 Neo4j</b>，图数据变更一律通过 Kafka {@code campus.graph.sync} 交给 graph-service。
 */
@SpringBootApplication
@EnableDiscoveryClient
@EnableFeignClients(basePackages = "com.campus.user.client")
@MapperScan("com.campus.user.mapper")
public class UserApplication {

    public static void main(String[] args) {
        SpringApplication.run(UserApplication.class, args);
    }
}
