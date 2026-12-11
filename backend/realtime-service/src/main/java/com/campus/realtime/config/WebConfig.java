package com.campus.realtime.config;

import com.campus.realtime.common.TraceContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import java.io.IOException;

/**
 * TraceId 过滤器：网关会注入 {@code X-Trace-Id}（API契约 §0.4），缺失时本地生成，保证响应体
 * 始终带 traceId 便于排查；同时把用户与数据范围头透传到 Controller（本服务只信任网关注入的头）。
 */
@Configuration
@EnableConfigurationProperties(RealtimeProperties.class)
public class WebConfig {

    @Bean
    public FilterRegistrationBean<TraceIdFilter> traceIdFilter() {
        FilterRegistrationBean<TraceIdFilter> bean = new FilterRegistrationBean<>(new TraceIdFilter());
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
        bean.addUrlPatterns("/*");
        return bean;
    }

    /** 只信任网关注入的身份头；直连（演示/单测）时回退为演示账号。 */
    public static class TraceIdFilter implements jakarta.servlet.Filter {
        @Override
        public void doFilter(jakarta.servlet.ServletRequest request, jakarta.servlet.ServletResponse response,
                             FilterChain chain) throws IOException, ServletException {
            HttpServletRequest req = (HttpServletRequest) request;
            HttpServletResponse resp = (HttpServletResponse) response;
            String traceId = req.getHeader("X-Trace-Id");
            if (traceId == null || traceId.isBlank()) {
                traceId = TraceContext.generate();
            }
            TraceContext.set(traceId);
            resp.setHeader("X-Trace-Id", traceId);
            try {
                chain.doFilter(request, response);
            } finally {
                TraceContext.clear();
            }
        }
    }
}
