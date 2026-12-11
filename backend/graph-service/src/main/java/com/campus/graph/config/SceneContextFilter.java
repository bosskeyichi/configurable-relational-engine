package com.campus.graph.config;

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
 * 把网关注入的 {@code X-User-Scene} 写进 {@link SceneDbContext}，请求结束清理。
 *
 * <p>为什么必须是独立的 Filter 而不是在 Controller 里设：结果库的查询发生在
 * DAO 层，Controller 设置时 DAO 可能已经执行过（比如过滤器的前置查询）。
 * Filter 是最早能拿到请求头的位置，保证整条链路都能读到。
 *
 * <p>顺序排在租户过滤器之前：租户过滤器本身要读库（配额等），
 * 它也需要已经确定的场景。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class SceneContextFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        try {
            SceneDbContext.set(request.getHeader("X-User-Scene"));
            chain.doFilter(request, response);
        } finally {
            // 线程复用：不清会把场景带到下一个请求
            SceneDbContext.clear();
        }
    }
}
