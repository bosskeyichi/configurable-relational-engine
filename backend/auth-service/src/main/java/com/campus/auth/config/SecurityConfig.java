package com.campus.auth.config;

import com.campus.auth.security.SecurityContextFilter;
import com.campus.common.api.ErrorCode;
import com.campus.common.api.R;
import com.campus.common.jwt.JwtTokenProvider;
import com.campus.common.web.IdentityHeaderFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * auth-service 安全配置。
 *
 * <p>认证在网关完成（L1），本服务做 L2 权限点级校验；BCrypt 强度 10（ADR-15）。
 * 过滤器顺序：{@link IdentityHeaderFilter}（X-User-* → UserContext）→
 * {@link SecurityContextFilter}（UserContext / Bearer → SecurityContext）。
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }

    /**
     * 注意：{@link SecurityContextFilter} <b>不注册为 Bean</b>。
     * 若暴露成 Bean，Boot 会把它自动注册到 Servlet 容器，在 Security 链之外先执行一次并在
     * {@code finally} 里清空 SecurityContext，导致 {@code @PreAuthorize} 全部判为匿名（401 假阳性）。
     */
    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, IdentityHeaderFilter identityHeaderFilter,
                                           JwtTokenProvider jwtTokenProvider,
                                           ObjectMapper objectMapper) throws Exception {
        SecurityContextFilter securityContextFilter = new SecurityContextFilter(jwtTokenProvider);
        http.csrf(csrf -> csrf.disable())
                .cors(cors -> cors.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(reg -> reg
                        .requestMatchers("/actuator/health", "/actuator/info", "/doc.html", "/v3/api-docs/**",
                                "/swagger-ui/**", "/error").permitAll()
                        .requestMatchers("/api/auth/login", "/api/auth/register", "/api/auth/refresh").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, e) ->
                                writeJson(res, objectMapper, ErrorCode.UNAUTHORIZED))
                        .accessDeniedHandler((req, res, e) ->
                                writeJson(res, objectMapper, ErrorCode.ROLE_FORBIDDEN)))
                .addFilterBefore(identityHeaderFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(securityContextFilter, IdentityHeaderFilter.class);
        return http.build();
    }

    private static void writeJson(jakarta.servlet.http.HttpServletResponse response, ObjectMapper mapper,
                                  ErrorCode code) throws java.io.IOException {
        response.setStatus(code.getHttpStatus());
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(mapper.writeValueAsString(R.fail(code)));
    }
}