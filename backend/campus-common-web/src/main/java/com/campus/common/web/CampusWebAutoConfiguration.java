package com.campus.common.web;

import com.campus.common.jwt.JwtTokenProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;

import java.util.Set;

/**
 * Servlet 侧公共能力自动装配。
 *
 * <p><b>IdentityHeaderFilter 不注册到 Servlet 容器</b>：它必须插入各服务 Spring Security 过滤器链的
 * 最前面（见各服务 {@code SecurityConfig}）。若既做 Bean 又 auto-register，会在链外先执行一次并于
 * {@code finally} 清空上下文，造成 {@code @PreAuthorize} 恒为匿名（401 假阳性）。
 * 这里显式把容器注册禁用掉。
 */
@AutoConfiguration
public class CampusWebAutoConfiguration {

    /** 有 JwtTokenProvider（多数服务都会自动装配）时，额外支持 Bearer 直连解析。 */
    @Bean
    @ConditionalOnMissingBean
    public IdentityHeaderFilter identityHeaderFilter(ObjectProvider<JwtTokenProvider> jwtTokenProvider) {
        return new IdentityHeaderFilter(jwtTokenProvider.getIfAvailable());
    }

    @Bean
    public FilterRegistrationBean<IdentityHeaderFilter> identityHeaderFilterRegistration(
            IdentityHeaderFilter identityHeaderFilter) {
        FilterRegistrationBean<IdentityHeaderFilter> registration = new FilterRegistrationBean<>(identityHeaderFilter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    @ConditionalOnMissingBean
    public GlobalExceptionHandler globalExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    @Bean
    @ConditionalOnMissingBean
    public TeachingScopeResolver teachingScopeResolver() {
        return principal -> (Set<Long>) null;
    }

    /** 默认实现：自增主键即业务主键。业务服务可提供自己的 Bean 覆盖（见 user-service 的 StudentSelfIdResolver）。 */
    @Bean
    @ConditionalOnMissingBean
    public SelfIdResolver selfIdResolver() {
        return SelfIdResolver.DEFAULT;
    }

    @Bean
    @ConditionalOnMissingBean
    public DataScopeAspect dataScopeAspect(TeachingScopeResolver teachingScopeResolver,
                                           org.springframework.beans.factory.ObjectProvider<SelfIdResolver> selfIds) {
        return new DataScopeAspect(teachingScopeResolver, selfIds.getIfAvailable(() -> SelfIdResolver.DEFAULT));
    }
}