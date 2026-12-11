package com.campus.realtime.config;

import com.campus.realtime.common.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.FilterChain;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 租户头过滤器用例（第十一轮：修 {@code GET /api/realtime/warnings} 无 {@code X-Tenant-Id} 时 500）。
 *
 * <p>缺陷根因不是仓储写错，而是<b>没有任何地方设置租户上下文</b>：
 * {@code WarningRepository.page()} 调 {@code TenantContext.get()}（未设置即抛），
 * 直连或网关未注入该头时整个列表接口 500。既有用例在 {@code @BeforeEach} 里自己 set 了上下文，
 * 恰好把缺失的那一环绕过去了——所以这里必须验"从头到尾没人 set 过"这条路径。
 */
class TenantHeaderFilterTest {

    private final TenantHeaderFilter filter = new TenantHeaderFilter();

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    /** 记录过滤器执行期间链路上看到的租户，用来证明上下文确实在 doFilter 内生效。 */
    private static FilterChain chainCapturing(AtomicReference<String> seen) {
        return (req, res) -> seen.set(TenantContext.currentOrDefault());
    }

    @Test
    @DisplayName("无 X-Tenant-Id：按 default 处理，不再抛「租户上下文未设置」")
    void missingHeaderFallsBackToDefault() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/realtime/warnings");
        MockHttpServletResponse res = new MockHttpServletResponse();
        AtomicReference<String> seen = new AtomicReference<>();

        filter.doFilter(req, res, chainCapturing(seen));

        assertEquals(TenantContext.DEFAULT, seen.get(), "无头请求必须落到 default，而不是让仓储层抛异常");
        assertEquals(200, res.getStatus());
    }

    @Test
    @DisplayName("请求结束后上下文被清理：线程复用不会把租户带到下一个请求")
    void contextClearedAfterRequest() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/realtime/warnings");
        req.addHeader(TenantHeaderFilter.TENANT_HEADER, "t2");

        filter.doFilter(req, new MockHttpServletResponse(), chainCapturing(new AtomicReference<>()));

        // 未清理的话，下一个请求（哪怕没带头）会读到 t2，而这类串数据不报错
        assertNull(currentTenant(), "过滤器必须在 finally 里清上下文");
    }

    @Test
    @DisplayName("合法租户头原样透传")
    void validTenantPassedThrough() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/realtime/warnings");
        req.addHeader(TenantHeaderFilter.TENANT_HEADER, "t2");
        AtomicReference<String> seen = new AtomicReference<>();

        filter.doFilter(req, new MockHttpServletResponse(), chainCapturing(seen));

        assertEquals("t2", seen.get());
    }

    @Test
    @DisplayName("非法租户头回 40005，且不落 default、不进入业务链路")
    void invalidTenantRejected() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/realtime/warnings");
        req.addHeader(TenantHeaderFilter.TENANT_HEADER, "Bad Tenant");
        MockHttpServletResponse res = new MockHttpServletResponse();
        AtomicReference<String> reached = new AtomicReference<>("not-called");

        filter.doFilter(req, res, (rq, rs) -> reached.set("called"));

        assertEquals(400, res.getStatus());
        assertTrue(res.getContentAsString().contains("40005"), "错误码要能被前端按统一响应体解析");
        assertEquals("not-called", reached.get(), "非法租户不得进入业务链路");
        assertNull(currentTenant(), "拒绝路径同样要保证上下文干净");
    }

    @Test
    @DisplayName("空白租户头按无头处理（网关可能注入空串）")
    void blankHeaderTreatedAsMissing() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/realtime/warnings");
        req.addHeader(TenantHeaderFilter.TENANT_HEADER, "   ");
        AtomicReference<String> seen = new AtomicReference<>();

        filter.doFilter(req, new MockHttpServletResponse(), chainCapturing(seen));

        assertEquals(TenantContext.DEFAULT, seen.get());
    }

    /** 读当前 ThreadLocal 而不触发 get() 的抛异常路径。 */
    private static String currentTenant() {
        try {
            return TenantContext.get();
        } catch (IllegalStateException e) {
            return null;
        }
    }
}
