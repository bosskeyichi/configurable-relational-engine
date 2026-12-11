package com.campus.analytics.config;

import com.campus.analytics.common.TraceContext;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 透传网关注入的 X-Trace-Id（§0.4）。
 * 用 Filter 而非拦截器：需要在异常处理器之前把 traceId 放进 ThreadLocal。
 */
@Configuration
public class WebConfig {

    @Bean
    public FilterRegistrationBean<Filter> traceFilter() {
        Filter filter = new Filter() {
            @Override
            public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                    throws java.io.IOException, jakarta.servlet.ServletException {
                if (request instanceof HttpServletRequest req) {
                    String traceId = req.getHeader("X-Trace-Id");
                    if (traceId != null && !traceId.isBlank()) {
                        TraceContext.set(traceId);
                    }
                }
                try {
                    chain.doFilter(request, response);
                } finally {
                    TraceContext.clear();
                }
            }
        };
        FilterRegistrationBean<Filter> bean = new FilterRegistrationBean<>(filter);
        bean.addUrlPatterns("/api/*");
        bean.setOrder(1);
        return bean;
    }
}
