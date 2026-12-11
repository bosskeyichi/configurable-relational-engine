package com.campus.auth;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * 认证授权服务（:8081）：注册、登录、刷新、登出、RBAC、账号锁定、令牌黑名单。
 */
@SpringBootApplication
@EnableDiscoveryClient
@MapperScan("com.campus.auth.mapper")
public class AuthApplication {

    public static void main(String[] args) {
        SpringApplication.run(AuthApplication.class, args);
    }
}
