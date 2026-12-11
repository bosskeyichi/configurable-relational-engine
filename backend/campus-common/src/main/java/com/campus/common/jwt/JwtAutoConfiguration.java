package com.campus.common.jwt;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * JWT 自动配置：{@code campus.jwt.*} 可来自 Nacos，热更新后新令牌使用新密钥。
 */
@AutoConfiguration
@EnableConfigurationProperties(JwtConfigProperties.class)
public class JwtAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public JwtTokenProvider jwtTokenProvider(JwtConfigProperties properties) {
        return new JwtTokenProvider(properties.toProperties());
    }
}
