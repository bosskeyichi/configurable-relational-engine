package com.campus.common.web;

import com.campus.common.auth.DataScope;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.constant.HeaderNames;
import com.campus.common.context.TraceContext;
import com.campus.common.jwt.JwtTokenProvider;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * 解析身份与 TraceId（契约 §0.4）。
 *
 * <p>身份来源优先级：
 * ① 网关注入的 {@code X-User-*} 头（生产链路，业务服务不重复解析 JWT）；
 * ② 无网关头但存在 {@code Authorization: Bearer}（本地自检/单服务调试/绕过网关的直连），
 * 用本服务持有的 {@link JwtTokenProvider} 解析同一套 claims。两条路径安全等级一致。
 *
 * <p>本 Filter 在容器层面被显式禁用注册（见 {@link CampusWebAutoConfiguration}），
 * 只允许出现在各服务的 Spring Security 过滤器链中，避免链外提前执行并在 finally 清空上下文。
 */
public class IdentityHeaderFilter extends OncePerRequestFilter {

    private final JwtTokenProvider jwtTokenProvider;

    public IdentityHeaderFilter() {
        this(null);
    }

    public IdentityHeaderFilter(JwtTokenProvider jwtTokenProvider) {
        this.jwtTokenProvider = jwtTokenProvider;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String traceId = request.getHeader(HeaderNames.TRACE_ID);
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "");
        }
        TraceContext.setTraceId(traceId);
        response.setHeader(HeaderNames.TRACE_ID, traceId);
        try {
            UserPrincipal principal = fromHeaders(request);
            if (principal == null) {
                principal = fromBearer(request);
            }
            if (principal != null) {
                UserContext.set(principal);
            }
            /* 场景上下文：分库后 DAO 靠它选库。
             *
             * 普通账号取网关注入的绑定场景；管理员可能是任意场景，同样读这个头。
             * 头缺失（离线任务、直连）时 SceneContext 自身回落 campus，
             * 与图服务的 default 口径一致。 */
            com.campus.common.scene.SceneContext.set(
                    request.getHeader(com.campus.common.constant.HeaderNames.USER_SCENE_ID));
            chain.doFilter(request, response);
        } finally {
            UserContext.clear();
            // 必须清：Tomcat 线程复用，不清会把场景带到下一个请求（查了别人的库且不报错）
            com.campus.common.scene.SceneContext.clear();
            TraceContext.clear();
        }
    }

    private static UserPrincipal fromHeaders(HttpServletRequest request) {
        String userId = request.getHeader(HeaderNames.USER_ID);
        if (userId == null || userId.isBlank()) {
            return null;
        }
        String account = request.getHeader(HeaderNames.USER_ACCOUNT);
        // 网关按 UTF-8 URL 编码写入，这里成对解码；解码失败回落原文，不把用户名字变成空
        String name = urlDecode(request.getHeader(HeaderNames.USER_NAME));
        List<String> roles = split(request.getHeader(HeaderNames.USER_ROLES));
        List<String> perms = split(request.getHeader(HeaderNames.USER_PERMS));
        DataScope scope = DataScope.parse(request.getHeader(HeaderNames.USER_SCOPE));
        return new UserPrincipal(Long.parseLong(userId), account,
                parseStudentId(request.getHeader(HeaderNames.USER_STUDENT_ID)),
                name, roles, perms, scope,
                request.getHeader(HeaderNames.USER_SCENE_ID));
    }

    /** 与网关的 urlEncode 成对；空值与非法编码都回落原文，不让姓名变成空串。 */
    private static String urlDecode(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        try {
            return java.net.URLDecoder.decode(raw, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return raw;
        }
    }

    /**
     * 学号头解析：缺失或格式非法一律按「未绑定学号」处理，不回退到 account。
     *
     * <p>为什么不抛异常：这个头是网关按账号表登记情况决定写不写的，教师/管理员本来就没有，
     * 学生没绑定也会没有。在这里抛会把「未绑定」变成 500，正确做法是让下游按 40002 语义返回。
     */
    private static Long parseStudentId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private UserPrincipal fromBearer(HttpServletRequest request) {
        if (jwtTokenProvider == null) {
            return null;
        }
        String header = request.getHeader(HeaderNames.AUTHORIZATION);
        if (header == null || !header.startsWith(HeaderNames.BEARER_PREFIX)) {
            return null;
        }
        Claims claims = jwtTokenProvider.parseQuietly(header.substring(HeaderNames.BEARER_PREFIX.length()).trim());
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

    private static List<String> split(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }
}
