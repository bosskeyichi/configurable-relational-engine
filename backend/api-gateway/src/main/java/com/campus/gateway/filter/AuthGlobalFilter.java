package com.campus.gateway.filter;

import com.campus.common.api.ErrorCode;
import com.campus.common.auth.DataScope;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.constant.HeaderNames;
import com.campus.common.jwt.JwtTokenProvider;
import com.campus.gateway.config.AuthRuleMatcher;
import com.campus.gateway.security.TenantHeaderSigner;
import com.campus.gateway.security.TokenBlacklistService;
import com.campus.gateway.support.GatewayErrorWriter;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.UUID;

/**
 * 全局 JWT 鉴权过滤器（L1 路径级，ADR-06 / ADR-15）。
 *
 * <p>流程：白名单放行 → 内部令牌/ADMIN 双通道 → 解析 Bearer → 校验签名/过期 → 查 Redis 黑名单 →
 * 角色白名单 → 注入 X-User-* 头 → 转发。失败返回契约错误码（20001/20002/20003/30001/30003）。
 */
@Component
public class AuthGlobalFilter implements GlobalFilter, Ordered {

    public static final int ORDER = -100;

    /**
     * 内部调用令牌请求头。
     *
     * <p>不放进 {@code HeaderNames}：那是"网关向下游注入的身份头"清单（契约 §0.4 冻结），
     * 这个是调用方带上来、网关只校验不转发的头，语义不同不能混放。
     */
    private static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";

    /** 租户头与签名头，与 graph-service 的 TenantFilter 对齐。 */
    private static final String TENANT_HEADER = "X-Tenant-Id";
    private static final String TENANT_SIGNATURE_HEADER = "X-Tenant-Signature";

    /** JWT 里的租户 claim。令牌没带就是单租户默认场景。 */
    private static final String CLAIM_TENANT = "tenant";

    /** 允许管理员按路由声明的场景白名单：不接受任意字符串，避免拼错的值穿透到下游。 */
    private static final java.util.Set<String> KNOWN_SCENES =
            java.util.Set.of("campus", "enterprise", "hospital",
                    "service-dispatch", "service-errand", "location-service");

    private static final Logger log = LoggerFactory.getLogger(AuthGlobalFilter.class);

    private final JwtTokenProvider jwtTokenProvider;
    private final AuthRuleMatcher ruleMatcher;
    private final TokenBlacklistService blacklistService;
    private final GatewayErrorWriter errorWriter;

    public AuthGlobalFilter(JwtTokenProvider jwtTokenProvider, AuthRuleMatcher ruleMatcher,
                            TokenBlacklistService blacklistService, GatewayErrorWriter errorWriter) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.ruleMatcher = ruleMatcher;
        this.blacklistService = blacklistService;
        this.errorWriter = errorWriter;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();
        String traceId = ensureTraceId(request, exchange);
        AuthRuleMatcher.Match match = ruleMatcher.match(path);
        // 标记本次请求落在"内部令牌或 ADMIN"的双通道规则上：后续 401/角色判定要按该口径收敛成 30003
        boolean internalOnlyMatch = false;

        if (match.decision() == AuthRuleMatcher.Decision.PUBLIC) {
            return chain.filter(exchange);
        }
        if (match.decision() == AuthRuleMatcher.Decision.DENY) {
            return errorWriter.write(exchange, ErrorCode.ROLE_FORBIDDEN, traceId);
        }
        // 管理端口是"内部令牌或 ADMIN"双通道，分两步走：
        // 1) 先看内部令牌——运维脚本没有 JWT，不能让它先撞上 401；
        // 2) 没有令牌再走 JWT，仅 ADMIN 角色放行，普通登录用户回 30003 而不是 30001。
        if (match.decision() == AuthRuleMatcher.Decision.INTERNAL_OR_ADMIN) {
            String internalToken = request.getHeaders().getFirst(INTERNAL_TOKEN_HEADER);
            if (ruleMatcher.isInternalTokenValid(internalToken)) {
                return chain.filter(exchange.mutate().request(stripIdentityHeaders(request)).build());
            }
            internalOnlyMatch = true;
        }

        String token = resolveToken(request);
        if (internalOnlyMatch && token == null) {
            // 内部令牌错/缺 + 没有 JWT：这是"入口不对"，不是"未登录"，回 30003 才能让调用方知道该换通道
            return errorWriter.write(exchange, ErrorCode.INTERNAL_TOKEN_INVALID, traceId);
        }
        if (match.decision() == AuthRuleMatcher.Decision.ANONYMOUS && token == null) {
            return chain.filter(exchange.mutate().request(stripIdentityHeaders(request)).build());
        }
        if (token == null) {
            return errorWriter.write(exchange, ErrorCode.UNAUTHORIZED, traceId);
        }

        Claims claims;
        try {
            claims = jwtTokenProvider.parse(token);
        } catch (ExpiredJwtException e) {
            return errorWriter.write(exchange, ErrorCode.TOKEN_EXPIRED, traceId);
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("JWT 非法 path={} err={}", path, e.getMessage());
            return errorWriter.write(exchange, ErrorCode.UNAUTHORIZED, traceId);
        }

        UserPrincipal principal;
        try {
            principal = jwtTokenProvider.toPrincipal(claims);
        } catch (RuntimeException e) {
            return errorWriter.write(exchange, ErrorCode.UNAUTHORIZED, traceId);
        }

        if (!JwtTokenProvider.TYPE_ACCESS.equals(claims.get(JwtTokenProvider.CLAIM_TYPE, String.class))) {
            return errorWriter.write(exchange, ErrorCode.UNAUTHORIZED, traceId);
        }

        if (match.decision() == AuthRuleMatcher.Decision.ROLE_REQUIRED && !hasAnyRole(principal, match.roles())) {
            return errorWriter.write(exchange, ErrorCode.ROLE_FORBIDDEN, traceId);
        }
        // 双通道上的登录用户：不是 ADMIN 就回 30003（入口不对），不是 30001（角色不够）。
        // 两者对调用方的含义不同：30001 意味着"换个角色再来"，30003 意味着"这个端点不面向业务角色"。
        if (internalOnlyMatch && !hasAnyRole(principal, match.roles())) {
            return errorWriter.write(exchange, ErrorCode.INTERNAL_TOKEN_INVALID, traceId);
        }

        String tenantClaim = claims.get(CLAIM_TENANT, String.class);
        Claims finalClaims = claims;
        return blacklistService.isRevoked(finalClaims.getId())
                .flatMap(revoked -> {
                    if (Boolean.TRUE.equals(revoked)) {
                        return errorWriter.write(exchange, ErrorCode.TOKEN_REVOKED, traceId);
                    }
                    ServerHttpRequest decorated = request.mutate()
                            .headers(headers -> {
                                applyIdentityHeaders(headers, principal, traceId);
                                applyTenantHeaders(headers, tenantClaim);
                            })
                            .build();
                    return chain.filter(exchange.mutate().request(decorated).build());
                });
    }

    /** header 里的中文按 UTF-8 URL 编码；null 与空串原样返回，不产生 "null" 字面量。 */
    private static String urlEncode(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        return java.net.URLEncoder.encode(raw, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void applyIdentityHeaders(HttpHeaders headers, UserPrincipal principal, String traceId) {
        headers.remove(HeaderNames.USER_ID);
        headers.remove(HeaderNames.USER_ACCOUNT);
        headers.remove(HeaderNames.USER_NAME);
        headers.remove(HeaderNames.USER_STUDENT_ID);
        headers.remove(HeaderNames.USER_ROLES);
        headers.remove(HeaderNames.USER_PERMS);
        headers.remove(HeaderNames.USER_SCOPE);
        /* 场景上下文两段式：
         * 1) 账号绑定了场景（企业 1001 / 医院 7001 / 学生）→ 强制用绑定值，
         *    客户端传什么都不作数，这是隔离红线；
         * 2) 账号未绑定（管理员）→ 保留客户端按路由传入的场景值。
         *    管理员要能浏览「医护端/员工端」页面，前端按 /hospital /enterprise
         *    路由前缀注入场景，后端据此取该场景的类型目录与数据。
         *    旧实现一律先删后按绑定写，管理员浏览医护端时后端仍按全局
         *    campus 判定类型，报「campus 不支持 Patient」——自己的页面打不开自己的图。 */
        String clientScene = headers.getFirst(HeaderNames.USER_SCENE_ID);
        headers.remove(HeaderNames.USER_SCENE_ID);
        headers.remove(HeaderNames.TRACE_ID);
        headers.set(HeaderNames.USER_ID, String.valueOf(principal.getUserId()));
        headers.set(HeaderNames.USER_ACCOUNT, nullSafe(principal.getAccount()));
        // 学号只在账号表登记过时注入。先删后写与其余身份头同理：不删的话客户端自己带一个
        // 学号就能越过「未绑定」直接查别的学生。未绑定时留空，下游按 40002 处理。
        if (principal.getStudentId() != null) {
            headers.set(HeaderNames.USER_STUDENT_ID, String.valueOf(principal.getStudentId()));
        }
        /* 中文姓名必须 URL 编码后放进 header：HTTP header 按 RFC 7230 是 ASCII，
         * 直接写中文会被容器按 ISO-8859-1 编码，下游读到的是「??」。
         * 用 URLEncoder 而不是 Base64：保持可读、排障时能直接看出原文。
         * 解码在 IdentityHeaderFilter，两边必须成对改。 */
        headers.set(HeaderNames.USER_NAME, urlEncode(principal.getName()));
        headers.set(HeaderNames.USER_ROLES, String.join(",", principal.getRoles()));
        headers.set(HeaderNames.USER_PERMS, String.join(",", principal.getPermissions()));
        headers.set(HeaderNames.USER_SCOPE,
                principal.getScope() == null ? DataScope.SELF.toScopeString() : principal.getScope().toScopeString());
        /* 场景头必须先删后写：与学号同理，客户端自带一个就能冒充别的场景。
         * 管理员没有绑定场景（null），此时不注入，下游回落到全局当前场景。 */
        /* 权限模型：
         *  - ADMIN 角色 = 跨场景运维视角，可以按当前路由浏览任意场景；前端传什么就用什么
         *    （不带时退回账号登记的场景）。「管理员能看所有场景」与「普通账号只看自己」
         *    是两件事，不能用一个「一律强制绑定」的规则同时表达。
         *  - 其他角色 = 强制用账号绑定场景，客户端传什么都不作数，这是隔离红线。 */
        boolean crossScene = principal.getRoles() != null && principal.getRoles().stream()
                .anyMatch(r -> "ADMIN".equalsIgnoreCase(r) || "SUPER_ADMIN".equalsIgnoreCase(r));
        String bound = principal.getSceneId();
        if (!crossScene && bound != null && !bound.isBlank()) {
            // 普通账号：强制账号绑定场景，客户端传什么都不作数
            headers.set(HeaderNames.USER_SCENE_ID, bound);
        } else if (crossScene) {
            /* 管理员：只有显式声明了合法场景才注入。
             *
             * 关键：没有任何声明时「什么都不注入」，让下游回落到「当前激活场景」。
             * 之前这里回落到 admin 账号登记的 campus，等于每次管理员浏览都被强行
             * 拉回校园——大屏社群分布显示「考研党」、行业方案榜单显示「课程N」，
             * 而页面标题却是企业（/scene/current 走的是激活场景）。
             * 两个数据源口径不一致，页面一半企业一半校园。 */
            if (clientScene != null && !clientScene.isBlank()) {
                String normalized = clientScene.trim().toLowerCase(java.util.Locale.ROOT);
                if (KNOWN_SCENES.contains(normalized)) {
                    headers.set(HeaderNames.USER_SCENE_ID, normalized);
                }
            }
        } else if (bound != null && !bound.isBlank()) {
            headers.set(HeaderNames.USER_SCENE_ID, bound);
        }
        headers.set(HeaderNames.TRACE_ID, traceId);
    }

    /**
     * 注入租户头与签名。
     *
     * <p>三个刻意的选择：
     * <ul>
     *   <li>先删客户端带上来的同名头再写：不删的话客户端可以直接把租户头塞进来，
     *       而下游只看到"有签名"这个事实，看不出它是网关写的还是客户端写的；</li>
     *   <li>令牌没有 tenant claim 时不写任何租户头：下游按 default 处理，
     *       这是单租户场景的正常路径，不是错误；</li>
     *   <li>密钥没配时不写签名头：下游会拒绝非默认租户，让配置缺失当场暴露，
     *       而不是签出一个空签名假装通过。</li>
     * </ul>
     */
    private static void applyTenantHeaders(HttpHeaders headers, String tenantId) {
        headers.remove(TENANT_HEADER);
        headers.remove(TENANT_SIGNATURE_HEADER);
        if (tenantId == null || tenantId.isBlank()) {
            return;
        }
        String trimmed = tenantId.trim();
        headers.set(TENANT_HEADER, trimmed);
        String signature = TenantHeaderSigner.sign(System.getenv(TenantHeaderSigner.SECRET_ENV), trimmed);
        if (signature != null) {
            headers.set(TENANT_SIGNATURE_HEADER, signature);
        }
    }

    private static ServerHttpRequest stripIdentityHeaders(ServerHttpRequest request) {
        return request.mutate().headers(headers -> {
            headers.remove(HeaderNames.USER_ID);
            headers.remove(HeaderNames.USER_ACCOUNT);
            headers.remove(HeaderNames.USER_NAME);
            headers.remove(HeaderNames.USER_STUDENT_ID);
            headers.remove(HeaderNames.USER_ROLES);
            headers.remove(HeaderNames.USER_PERMS);
            headers.remove(HeaderNames.USER_SCOPE);
            // 未登录/公开路径一律剥掉客户端自带的租户头：这条路没有经过 JWT 校验，
            // 留着头等于给"直连伪造租户"开一条穿过网关的通道
            headers.remove(TENANT_HEADER);
            headers.remove(TENANT_SIGNATURE_HEADER);
        }).build();
    }

    private static String nullSafe(String v) {
        return v == null ? "" : v;
    }

    private static boolean hasAnyRole(UserPrincipal principal, List<String> required) {
        if (required == null || required.isEmpty()) {
            return true;
        }
        return required.stream().anyMatch(principal::hasRole);
    }

    private static String resolveToken(ServerHttpRequest request) {
        String header = request.getHeaders().getFirst(HeaderNames.AUTHORIZATION);
        if (header != null && header.startsWith(HeaderNames.BEARER_PREFIX)) {
            String token = header.substring(HeaderNames.BEARER_PREFIX.length()).trim();
            return token.isEmpty() ? null : token;
        }
        // WebSocket 握手在 query 传 token（契约 §0.1 / §7.1）
        String queryToken = request.getQueryParams().getFirst("token");
        return queryToken == null || queryToken.isBlank() ? null : queryToken.trim();
    }

    private static String ensureTraceId(ServerHttpRequest request, ServerWebExchange exchange) {
        String traceId = request.getHeaders().getFirst(HeaderNames.TRACE_ID);
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "");
        }
        exchange.getResponse().getHeaders().set(HeaderNames.TRACE_ID, traceId);
        return traceId;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
