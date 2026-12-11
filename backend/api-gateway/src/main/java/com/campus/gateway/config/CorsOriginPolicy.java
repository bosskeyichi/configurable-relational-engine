package com.campus.gateway.config;

import org.springframework.util.AntPathMatcher;

import java.util.List;

/**
 * 跨域允许来源策略。
 *
 * <p>为什么不再用 {@code allowedOriginPatterns("*")}：它与 {@code allowCredentials(true)} 同时使用时，
 * 任意站点都能借用户浏览器里的凭证发起带 Cookie/Authorization 的请求并读取响应。
 * 单机开发看不出问题，一旦部署到局域网或域名，这个组合就是一个可被任意页面利用的入口。
 *
 * <p>默认值只覆盖本机开发端口：这样本机联调不需要额外配置，
 * 而局域网/域名部署必须显式设置 {@code CAMPUS_CORS_ALLOWED_ORIGIN_PATTERNS}，
 * 与 notification-service 的 WebSocket 来源口径保持一致。
 */
public final class CorsOriginPolicy {

    /** 配置项缺失时的兜底来源：只放本机，不放 {@code *}。 */
    public static final List<String> LOCAL_DEV_DEFAULTS = List.of(
            "http://localhost:5173",
            "http://127.0.0.1:5173",
            "http://localhost:8080",
            "http://127.0.0.1:8080");

    private final AntPathMatcher matcher = new AntPathMatcher();
    private final List<String> patterns;

    public CorsOriginPolicy(List<String> patterns) {
        List<String> cleaned = patterns == null ? List.of() : patterns.stream()
                .filter(p -> p != null && !p.isBlank())
                .map(String::trim)
                .toList();
        this.patterns = cleaned.isEmpty() ? LOCAL_DEV_DEFAULTS : cleaned;
    }

    /** 解析逗号分隔的配置值；空串回落到本机默认。 */
    public static CorsOriginPolicy fromCommaSeparated(String raw) {
        if (raw == null || raw.isBlank()) {
            return new CorsOriginPolicy(LOCAL_DEV_DEFAULTS);
        }
        return new CorsOriginPolicy(java.util.Arrays.stream(raw.split(",")).toList());
    }

    public List<String> getPatterns() {
        return patterns;
    }

    /** 供配置自检用：允许 {@code *} 只应出现在明确要求放开的环境里。 */
    public boolean allowsAnyOrigin() {
        return patterns.stream().anyMatch("*"::equals);
    }

    public boolean isAllowed(String origin) {
        if (origin == null || origin.isBlank()) {
            return true;
        }
        for (String pattern : patterns) {
            if ("*".equals(pattern) || matcher.match(pattern, origin)) {
                return true;
            }
        }
        return false;
    }
}
