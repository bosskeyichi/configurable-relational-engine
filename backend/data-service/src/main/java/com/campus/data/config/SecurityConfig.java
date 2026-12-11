package com.campus.data.config;

import com.campus.common.web.IdentityHeaderFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * 安全配置：认证在网关（L1，JWT 校验），本服务只做 L2 权限点校验（@PreAuthorize）。
 *
 * <p>权限点（API 契约 §3，前缀 data:*）：data:overview:read / data:job:read /
 * data:job:trigger / data:quality:read / data:dict:read / data:ods:read / data:portrait:read。
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, IdentityHeaderFilter identityHeaderFilter)
            throws Exception {
        SecurityContextRelay relay = new SecurityContextRelay();
        http.csrf(csrf -> csrf.disable())
                .cors(cors -> cors.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(reg -> reg
                        .requestMatchers("/actuator/health", "/actuator/info", "/error").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .addFilterBefore(identityHeaderFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(relay, IdentityHeaderFilter.class);
        return http.build();
    }

    /**
     * 网关已把身份放进 X-User-* 头，IdentityHeaderFilter 还原到 UserContext；
     * 这里把 UserContext 搬到 SecurityContext，@PreAuthorize 才能取到 authorities。
     */
    static class SecurityContextRelay extends OncePerRequestFilter {

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                        FilterChain chain) throws ServletException, IOException {
            var principal = com.campus.common.web.UserContext.get();
            if (principal != null && SecurityContextHolder.getContext().getAuthentication() == null) {
                // toAuthorities() 同时给出 ROLE_* 与权限点，@PreAuthorize 两种写法都可用
                List<GrantedAuthority> authorities = principal.toAuthorities().stream()
                        .map(SimpleGrantedAuthority::new)
                        .map(GrantedAuthority.class::cast)
                        .toList();
                var auth = new UsernamePasswordAuthenticationToken(principal, null, authorities);
                SecurityContextHolder.getContext().setAuthentication(auth);
            }
            try {
                chain.doFilter(request, response);
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }
}
