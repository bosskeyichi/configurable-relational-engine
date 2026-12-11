package com.campus.auth.security;

import com.campus.common.auth.UserPrincipal;
import com.campus.common.jwt.JwtTokenProvider;
import com.campus.common.web.UserContext;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * 把当前身份写进 Spring Security 上下文，供 {@code @PreAuthorize("hasAuthority('...')")} 完成
 * L2 权限点级校验（ADR-06）。
 *
 * <p>身份来源优先级：
 * ① 网关注入的 {@code X-User-*}（生产链路，见 {@link UserContext}）；
 * ② 直连场景（本地自检/单服务调试）兜底用本服务持有的 {@link JwtTokenProvider} 解析 Bearer 令牌，
 * 避免 auth-service 只能经网关验证。两条路径都用同一密钥与同一 claims 契约，安全等级一致。
 */
public class SecurityContextFilter extends OncePerRequestFilter {

    private final JwtTokenProvider jwtTokenProvider;

    public SecurityContextFilter(JwtTokenProvider jwtTokenProvider) {
        this.jwtTokenProvider = jwtTokenProvider;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() == null) {
            UserPrincipal principal = UserContext.get();
            if (principal == null) {
                principal = fromBearer(request);
            }
            if (principal != null) {
                List<GrantedAuthority> authorities = principal.toAuthorities().stream()
                        .map(SimpleGrantedAuthority::new)
                        .map(GrantedAuthority.class::cast)
                        .toList();
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(principal, null, authorities));
            }
        }
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private UserPrincipal fromBearer(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            return null;
        }
        Claims claims = jwtTokenProvider.parseQuietly(header.substring(7).trim());
        if (claims == null || !JwtTokenProvider.TYPE_ACCESS.equals(
                claims.get(JwtTokenProvider.CLAIM_TYPE, String.class))) {
            return null;
        }
        try {
            return jwtTokenProvider.toPrincipal(claims);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
