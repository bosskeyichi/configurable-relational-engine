package com.campus.realtime.config;

import com.campus.common.scene.SceneContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 把网关注入的 {@code X-User-Scene} 写进 {@link SceneContext}，请求结束清理。
 *
 * <p>本服务没有引入 campus-common-web（那会带进整套 Spring MVC 自动配置与
 * UserContext 体系），所以在这里单独挂一个最简过滤器。
 *
 * <p>顺序早于租户过滤器：数据源路由要在任何 SQL 执行前就能读到场景。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class SceneContextFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        try {
            SceneContext.set(request.getHeader("X-User-Scene"));
            chain.doFilter(request, response);
        } finally {
            // 线程复用：不清会把场景带到下一个请求
            SceneContext.clear();
        }
    }
}
