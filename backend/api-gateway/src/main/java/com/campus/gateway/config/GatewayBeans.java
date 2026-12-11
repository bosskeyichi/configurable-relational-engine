package com.campus.gateway.config;

import com.campus.common.jwt.JwtTokenProvider;
import com.campus.gateway.security.TokenBlacklistService;
import com.campus.gateway.support.GatewayErrorWriter;
import com.campus.gateway.filter.AuthGlobalFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 网关核心 Bean 装配。
 */
@Configuration
public class GatewayBeans {

    @Bean
    public AuthRuleMatcher authRuleMatcher(AuthRulesProperties properties) {
        return new AuthRuleMatcher(properties);
    }

    @Bean
    public AuthGlobalFilter authGlobalFilter(JwtTokenProvider jwtTokenProvider,
                                             AuthRuleMatcher authRuleMatcher,
                                             TokenBlacklistService blacklistService,
                                             GatewayErrorWriter errorWriter) {
        return new AuthGlobalFilter(jwtTokenProvider, authRuleMatcher, blacklistService, errorWriter);
    }
}
