package com.campus.file.config;

import com.campus.common.web.IdentityHeaderFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * 注册身份解析过滤器。
 *
 * <p>本服务未引入 spring-boot-starter-security：文件服务没有角色白名单要判（L1 在网关），
 * 也不需要方法级权限注解，引全套 Security 只为注册一个 Filter 不划算，反而增加过滤器链串扰风险。
 *
 * <p>campus-common-web 的自定义 Bean 名已是 identityHeaderFilterRegistration（且被 setEnabled(false)），
 * 这里必须用不同的 Bean 名，否则 Spring 因「同名 Bean 重复定义」直接拒绝启动（已实测）。
 */
@Configuration
public class FilterConfig {

    @Bean
    public FilterRegistrationBean<IdentityHeaderFilter> fileIdentityFilterRegistration(
            IdentityHeaderFilter filter) {
        FilterRegistrationBean<IdentityHeaderFilter> reg = new FilterRegistrationBean<>(filter);
        reg.addUrlPatterns("/*");
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return reg;
    }
}