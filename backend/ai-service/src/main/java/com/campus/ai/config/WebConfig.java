package com.campus.ai.config;

import com.campus.ai.common.TraceContext;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import java.io.IOException;

/** TraceId 过滤器：透传或生成 X-Trace-Id，保证响应体始终带 traceId 便于排查。 */
@Configuration
public class WebConfig {

    @Bean
    public FilterRegistrationBean<Filter> traceIdFilter() {
        FilterRegistrationBean<Filter> bean = new FilterRegistrationBean<>(new TraceIdFilter());
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
        bean.addUrlPatterns("/*");
        return bean;
    }

    /** 独立 Filter 实现类（不写 lambda 匿名类，避免函数式接口注解冲突）。 */
    static class TraceIdFilter implements Filter {
        @Override
        public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                throws IOException, ServletException {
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
