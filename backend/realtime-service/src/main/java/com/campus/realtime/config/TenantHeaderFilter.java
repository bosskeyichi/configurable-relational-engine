package com.campus.realtime.config;

import com.campus.realtime.common.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 把网关注入的 {@code X-Tenant-Id} 写进 {@link TenantContext}，请求结束清理。
 *
 * <h3>为什么必须有这个过滤器</h3>
 * 仓储层的读写一律走 {@code TenantContext.get()}（"忘了设租户"必须当场失败，不能按默认租户兜底）。
 * 但服务里此前<b>没有任何地方设置它</b>，于是 {@code GET /api/realtime/warnings} 在直连或
 * 网关未注入该头时直接 500（{@code IllegalStateException: 租户上下文未设置}）。
 * 单测覆盖不到：{@code TrajectoryWarningServiceTest} 自己在 {@code @BeforeEach} 里 set 了上下文，
 * 恰好绕过了缺失的那一环。这是"测试自建前提"造成的盲区，不是用例写错。
 *
 * <h3>口径：无头按 default，有头非法即拒</h3>
 * 与 graph-service 的 {@code TenantFilter} 一致：
 * <ul>
 *   <li>不带头的请求按 {@code default} 处理——默认租户是公共演示数据，不构成越权，
 *       且改造前的单租户行为逐字节不变；</li>
 *   <li>带了但字符集不符（或超长）直接 40005，<b>不静默落 default</b>：
 *       把写错的租户当默认租户，等于让一次配置错误变成"数据写进了别的租户"。</li>
 * </ul>
 *
 * <h3>为什么不校验签名</h3>
 * graph-service 那边校验 {@code X-Tenant-Signature}，因为它的写路径会跨租户改图。
 * 本服务只读写自己的 {@code warning_event}，且 {@code tenant_id} 只用于过滤，
 * 加签名意味着运维脚本每次都要算 HMAC——成本与收益不成比例。
 * 真要收紧，应在网关侧统一做，而不是每个服务各写一套。
 */
@Component
@Order(0)
public class TenantHeaderFilter extends OncePerRequestFilter {

    /** 网关从 JWT 取 tenantId claim 后写入的头。 */
    public static final String TENANT_HEADER = "X-Tenant-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String raw = request.getHeader(TENANT_HEADER);
        String tenant = raw == null || raw.isBlank() ? TenantContext.DEFAULT : raw.trim();
        if (!TenantContext.isValid(tenant)) {
            // 用统一响应体形状而不是裸 400：前端按 {code,message,data} 解析，
            // 混两种格式会让错误提示变成"未知错误"
            writeInvalidTenant(response, tenant);
            return;
        }
        TenantContext.set(tenant);
        try {
            chain.doFilter(request, response);
        } finally {
            // 容器线程复用：不清理会把 A 租户带到 B 的请求上，而这类串数据不报错
            TenantContext.clear();
        }
    }

    private static void writeInvalidTenant(HttpServletResponse response, String tenant) throws IOException {
        response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":40005,\"message\":\"租户标识非法\",\"data\":null}");
    }
}
