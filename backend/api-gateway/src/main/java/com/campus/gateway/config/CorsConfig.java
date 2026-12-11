package com.campus.gateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * 跨域配置。前端 Vue3 dev server（5173）与 Nginx 同源部署都要支持。
 *
 * <h3>为什么是 {@link CorsWebFilter} 而不是 {@code WebFluxConfigurer.addCorsMappings}</h3>
 * 这是第十六轮 t55 修的真实阻断：原来实现 {@code addCorsMappings}，配置写了、
 * 单测也全绿，但<b>网关对白名单内的来源照样返回 403 且响应头没有
 * {@code Access-Control-Allow-Origin}</b>，等于第二台设备根本打不开网站。
 *
 * <p>根因：{@code addCorsMappings} 的注册由 {@code WebFluxConfigurer} 落到
 * {@code RequestMappingHandlerMapping} 上，只对 <b>@Controller 的注解式映射</b>生效。
 * Spring Cloud Gateway 的路由走 {@code RoutePredicateHandlerMapping} 这条独立链路，
 * 不经过那个 mapping，所以 CORS 配置对它完全不可见——不是配置错，是挂错了位置。
 *
 * <p>{@code CorsWebFilter} 是 WebFlux 过滤器链上的 Bean，处在路由分发<b>之前</b>，
 * 对所有请求（含未匹配路由、含 {@code /actuator/**}）一律生效。
 *
 * <h3>为什么不用 {@code spring.cloud.gateway.globalcors}</h3>
 * 那个配置项只作用于网关的 {@code FilteringWebHandler}，对 {@code /actuator/**}
 * 这类不经路由的端点无效。t49 的实测里 {@code GET /actuator/health} 也没有 CORS 头，
 * 正说明需要一层覆盖全链路的过滤器。而且 globalcors 是 YAML 驱动，
 * 与现有的 {@link CorsOriginPolicy}（Java 侧策略对象、有单测）会形成两套判定口径。
 *
 * <h3>必须保住的反向陷阱（t4 修的）</h3>
 * {@code allowedOriginPatterns} 传<b>空数组</b>时，Spring 内部用
 * {@code ObjectUtils.isEmpty} 判定，会把它填成 {@code "*"}——即「空清单 = 全放」，
 * 与安全意图完全相反。{@link CorsOriginPolicy} 保证空清单不会变成 {@code *}
 * （它会回落到本机开发端口清单）。本类只用 {@code policy.getPatterns()}，
 * <b>不直接调 {@code allowedOriginPatterns(new String[0])}</b>，
 * 并在下面加了显式断言把这个前提钉住。
 */
@Configuration
public class CorsConfig {

    private final CorsOriginPolicy originPolicy;

    public CorsConfig(
            @org.springframework.beans.factory.annotation.Value(
                    "${campus.gateway.cors.allowed-origin-patterns:}") String allowedOrigins) {
        this.originPolicy = CorsOriginPolicy.fromCommaSeparated(allowedOrigins);
    }

    /**
     * 全局 CORS 过滤器。
     *
     * <p>放在过滤器链上而不是 mapping 上：见类注释——网关路由不经过
     * {@code RequestMappingHandlerMapping}，挂在 mapping 上的配置对它是不可见的。
     */
    @Bean
    public CorsWebFilter corsWebFilter() {
        List<String> patterns = originPolicy.getPatterns();
        // 反向陷阱的守卫：空清单绝不能落到 Spring 手里被填成 "*"。
        // 策略对象已保证非空，这里再断一次是为了「将来有人改策略时不至于静默全放」。
        if (patterns == null || patterns.isEmpty()) {
            throw new IllegalStateException(
                    "CORS 允许来源不能为空：空数组会被 Spring 内部填成 \"*\"（等价全放）。"
                            + "默认应由 CorsOriginPolicy 回落本机开发端口；"
                            + "要放开请显式配置 CAMPUS_CORS_ALLOWED_ORIGIN_PATTERNS。");
        }

        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(patterns);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH"));
        config.setAllowedHeaders(List.of("*"));
        config.setExposedHeaders(List.of("X-Trace-Id"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        // 覆盖全部路径：路由请求、/actuator/**、以及未匹配路由的 404 都要带 CORS 头，
        // 否则前端拿到的错误信息会被浏览器当成 CORS 失败，排查方向直接被带偏。
        source.registerCorsConfiguration("/**", config);
        return new CorsWebFilter(source);
    }

    public CorsOriginPolicy getOriginPolicy() {
        return originPolicy;
    }
}
