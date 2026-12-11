package com.campus.graph.config;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.engine.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.function.Supplier;

/**
 * 读网关透传的 {@code X-Tenant-Id}，校验签名后写入 {@link TenantContext}，请求结束清理。
 *
 * <p>为什么必须 {@code finally} 清理：容器线程是复用的，不清理会把 A 租户带到 B 的请求上。
 * 这类串数据不报错，只会让两个租户的图数据混在一起。
 *
 * <h3>为什么还要签名</h3>
 * 这个头由网关注入，但服务端口一旦被直连，头就是客户端随便写的——改一个头就能读到
 * 别人的租户数据。所以带 {@code X-Tenant-Id} 的请求必须同时带 {@code X-Tenant-Signature}
 * （HMAC-SHA256，见 {@link TenantSignature}），校验不过直接 40004。
 *
 * <p>不带这个头的请求按 {@code default} 处理，与改造前一致（设计 §1.1 C-06）。
 * 这条不构成绕过：默认租户是公共演示数据，不是别的租户的数据。
 * 带了但非法（字符集不符）回 40005，不落默认租户——把写错的租户静默当默认租户，
 * 等于让一次配置错误变成"数据写进了别的租户"。
 */
@Component
@Order(0)
public class TenantFilter extends OncePerRequestFilter {

    /** 网关从 JWT 取 tenantId claim 后写入的头。 */
    public static final String TENANT_HEADER = "X-Tenant-Id";

    /** 与 {@link #TENANT_HEADER} 配对的签名头。 */
    public static final String SIGNATURE_HEADER = "X-Tenant-Signature";

    /** 密钥来源。默认读环境变量；测试用构造器注入，避免为了跑单测去改进程环境。 */
    private final Supplier<String> secretSource;

    /**
     * 配额与名单。为 null 时不启用名单判定，行为与改造前一致。
     *
     * <p>名单放在过滤器而不是各控制器：准入是"能不能进这个服务"的问题，
     * 每个入口各判一遍必然漏掉新加的接口。
     */
    private final com.campus.graph.service.TenantQuotaService quotaService;

    public TenantFilter() {
        this(() -> System.getenv(TenantSignature.SECRET_ENV), null);
    }

    public TenantFilter(Supplier<String> secretSource) {
        this(secretSource, null);
    }

    /**
     * 注入密钥来源与配额服务。public 是为了让测试与需要从别处取密钥的部署直接构造，
     * 不必为了读一个环境变量去改整个进程环境。
     */
    public TenantFilter(Supplier<String> secretSource,
                        com.campus.graph.service.TenantQuotaService quotaService) {
        this.secretSource = secretSource;
        this.quotaService = quotaService;
    }

    /**
     * Spring 装配入口：{@link Supplier} 不是可注入类型，不能直接标在带 Supplier 的构造上，
     * 否则容器会尝试解析 Supplier 这个接口而启动失败。这里显式给一个只收配额服务的构造，
     * 密钥仍从环境变量读。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public TenantFilter(com.campus.graph.service.TenantQuotaService quotaService) {
        this(() -> System.getenv(TenantSignature.SECRET_ENV), quotaService);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String raw = request.getHeader(TENANT_HEADER);
        if (raw == null || raw.isBlank()) {
            // 未带头：公开路径（登录、健康检查）走这里，按默认租户处理。
            // 默认租户同样要过名单与 IP 熔断——"没带头"不是绕过准入的理由
            if (!admit(TenantContext.DEFAULT, request, response)) {
                return;
            }
            TenantContext.set(TenantContext.DEFAULT);
            try {
                chain.doFilter(request, response);
            } finally {
                TenantContext.clear();
            }
            return;
        }

        String tenant = raw.trim();
        if (!TenantContext.isValid(tenant)) {
            // 用 BusinessException 的响应形状（R 包装）而不是裸 400：
            // 前端按统一响应体解析，混两种格式会让错误提示变成"未知错误"
            writeError(response, ErrorCode.TENANT_INVALID, tenant);
            return;
        }

        String secret = secretSource.get();
        if (secret == null || secret.isBlank()) {
            // 服务端没配密钥：拒绝而不是跳过校验。跳过校验等于签名这层从来不存在，
            // 而"没配密钥"在部署时是个必须当场暴露的配置缺失。
            writeError(response, ErrorCode.CROSS_TENANT_WRITE, "服务端未配置 " + TenantSignature.SECRET_ENV);
            return;
        }
        if (!TenantSignature.verify(secret, tenant, request.getHeader(SIGNATURE_HEADER))) {
            writeError(response, ErrorCode.CROSS_TENANT_WRITE, "租户签名校验失败：" + tenant);
            return;
        }

        if (!admit(tenant, request, response)) {
            return;
        }

        TenantContext.set(tenant);
        try {
            chain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }

    /**
     * 准入与 IP 熔断。
     *
     * <p>放在签名校验之后：签名不过的请求连"代表哪个租户"都还不成立，
     * 先按租户查名单会读到一个未被证明的身份。
     *
     * @return false 表示已写错误响应，调用方必须直接返回
     */
    private boolean admit(String tenant, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (quotaService == null) {
            return true;
        }
        String ip = clientIp(request);
        if (quotaService.isIpBlocked(tenant, ip)) {
            writeError(response, ErrorCode.TENANT_NOT_ALLOWED, "IP " + ip + " 已被熔断");
            return false;
        }
        try {
            quotaService.assertTenantAllowed(tenant);
            return true;
        } catch (BizException e) {
            writeError(response, ErrorCode.TENANT_NOT_ALLOWED, tenant);
            return false;
        }
    }

    /** 与 AuthController 同一取法：优先 X-Forwarded-For 的第一跳。 */
    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String detail) throws IOException {
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":" + code.getCode() + ",\"message\":\"" + code.getMsg()
                + "：" + detail + "\",\"data\":null}");
    }

    /** 供其它组件构造同形状错误用，避免两处拼字符串。 */
    public static BizException invalidTenant(String tenant) {
        return new BizException(ErrorCode.TENANT_INVALID, tenant);
    }
}
