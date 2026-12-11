package com.campus.graph.config;

import com.campus.graph.common.ErrorCode;
import com.campus.graph.engine.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code X-Tenant-Id} 服务间签名（项目负责人确认 K-08）。
 *
 * <p>要证明的是：绕过网关直连服务、自己写一个 {@code X-Tenant-Id} 的请求拿不到租户身份。
 * 这条不成立的话，前缀隔离只挡住了"走网关的正常请求"，挡不住"直接打端口"。
 */
class TenantSignatureTest {

    /** 固定向量：算法或编码改了这条会立刻红，两侧实现靠它对齐口径。 */
    private static final String SECRET = "test-secret";
    private static final String TENANT = "t2";
    private static final String EXPECTED =
            "be435e44ecc9c38f1af9c41209ee57f59ce8fcbf7a0cb7ef7785c96d92c5c225";

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    // ---------------------------------------------------------------- 算法本身

    @Test
    @DisplayName("固定向量：同一密钥与租户必须算出同一个签名")
    void signatureMatchesFixedVector() {
        assertEquals(EXPECTED, TenantSignature.sign(SECRET, TENANT),
                "算法或编码方式变了，需要同步改网关侧 TenantHeaderSigner 与文档");
    }

    @Test
    @DisplayName("密钥或入参缺失：sign 返回 null，verify 一律不通过")
    void missingInputsNeverPass() {
        assertNull(TenantSignature.sign(null, TENANT));
        assertNull(TenantSignature.sign("", TENANT));
        assertNull(TenantSignature.sign("   ", TENANT));
        assertNull(TenantSignature.sign(SECRET, null));

        assertFalse(TenantSignature.verify(null, TENANT, EXPECTED));
        assertFalse(TenantSignature.verify("", TENANT, EXPECTED));
        assertFalse(TenantSignature.verify(SECRET, TENANT, null));
        assertFalse(TenantSignature.verify(SECRET, TENANT, ""));
        assertFalse(TenantSignature.verify(SECRET, TENANT, "   "));
    }

    @Test
    @DisplayName("签名比对：换租户、换密钥、改一位都通不过")
    void tamperedSignatureRejected() {
        assertTrue(TenantSignature.verify(SECRET, TENANT, EXPECTED));
        // 大小写与首尾空格容错：签名是十六进制，大小写不是信息
        assertTrue(TenantSignature.verify(SECRET, TENANT, EXPECTED.toUpperCase()));
        assertTrue(TenantSignature.verify(SECRET, TENANT, "  " + EXPECTED + "  "));

        assertFalse(TenantSignature.verify("other-secret", TENANT, EXPECTED), "换密钥必须失败");
        assertFalse(TenantSignature.verify(SECRET, "t3", EXPECTED), "换租户必须失败，否则一个签名能冒充所有租户");
        // 只改最后一位：逐字节比对的实现会在这里暴露"前缀相同就算过"的问题
        String flipped = EXPECTED.substring(0, EXPECTED.length() - 1)
                + (EXPECTED.endsWith("5") ? "6" : "5");
        assertFalse(TenantSignature.verify(SECRET, TENANT, flipped));
    }

    // ---------------------------------------------------------------- 过滤器

    @Test
    @DisplayName("正确签名：放行，上下文取到该租户，请求结束已清理")
    void validSignaturePasses() throws Exception {
        TenantFilter filter = new TenantFilter(() -> SECRET);
        String[] seen = new String[1];
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request(TENANT, EXPECTED), response, (req, res) -> seen[0] = TenantContext.get());

        assertEquals(TENANT, seen[0]);
        assertEquals(200, response.getStatus());
        assertThrows(IllegalStateException.class, TenantContext::get, "请求结束必须清理上下文");
    }

    @Test
    @DisplayName("伪造头（直连服务，不带签名）：40004 拒绝，不进入后续链路")
    void forgedHeaderRejected() throws Exception {
        TenantFilter filter = new TenantFilter(() -> SECRET);
        String[] seen = new String[1];
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request(TENANT, null), response, (req, res) -> seen[0] = "SHOULD_NOT_RUN");

        assertNull(seen[0], "伪造租户头的请求不能进入业务链路");
        assertTrue(response.getContentAsString().contains(String.valueOf(ErrorCode.CROSS_TENANT_WRITE.getCode())),
                "响应体要带 40004：" + response.getContentAsString());
        assertThrows(IllegalStateException.class, TenantContext::get, "被拒的请求不能留下租户上下文");
    }

    @Test
    @DisplayName("签名错误：用别的密钥签出来的一律拒绝")
    void wrongSignatureRejected() throws Exception {
        TenantFilter filter = new TenantFilter(() -> SECRET);
        String[] seen = new String[1];
        MockHttpServletResponse response = new MockHttpServletResponse();

        String foreign = TenantSignature.sign("attacker-secret", TENANT);
        filter.doFilter(request(TENANT, foreign), response, (req, res) -> seen[0] = "SHOULD_NOT_RUN");

        assertNull(seen[0]);
        assertTrue(response.getContentAsString().contains("40004"));
    }

    @Test
    @DisplayName("拿别人租户的签名换成自己的头：拒绝（签名绑的是租户 id 本身）")
    void signatureBoundToTenant() throws Exception {
        TenantFilter filter = new TenantFilter(() -> SECRET);
        String[] seen = new String[1];
        MockHttpServletResponse response = new MockHttpServletResponse();

        // 攻击者手里有一份合法签名，但那是 t3 的；改成 t2 重放
        String t3Signature = TenantSignature.sign(SECRET, "t3");
        filter.doFilter(request(TENANT, t3Signature), response, (req, res) -> seen[0] = "SHOULD_NOT_RUN");

        assertNull(seen[0], "签名必须绑定租户 id，否则一个合法签名能冒充任意租户");
    }

    @Test
    @DisplayName("服务端未配置密钥：拒绝而不是跳过校验")
    void missingSecretRejects() throws Exception {
        TenantFilter filter = new TenantFilter(() -> null);
        String[] seen = new String[1];
        MockHttpServletResponse response = new MockHttpServletResponse();

        // 用任意签名都不行：密钥缺失时校验根本没有依据
        filter.doFilter(request(TENANT, EXPECTED), response, (req, res) -> seen[0] = "SHOULD_NOT_RUN");

        assertNull(seen[0], "密钥缺失必须拒绝：跳过校验等于签名这层从来不存在");
        assertTrue(response.getContentAsString().contains("40004"));
        assertTrue(response.getContentAsString().contains(TenantSignature.SECRET_ENV),
                "错误信息要点名缺哪个环境变量，否则部署时不知道去配什么：" + response.getContentAsString());
    }

    @Test
    @DisplayName("不带租户头（公开路径）：按 default 放行，与改造前一致")
    void noHeaderFallsBackToDefault() throws Exception {
        TenantFilter filter = new TenantFilter(() -> null);
        String[] seen = new String[1];
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request(null, null), response, (req, res) -> seen[0] = TenantContext.get());

        assertEquals(TenantContext.DEFAULT, seen[0], "公开路径按默认租户处理，不能因为没配密钥就整体拒绝");
        assertEquals(200, response.getStatus());
    }

    @Test
    @DisplayName("非法租户 id：40005，且在签名校验之前就拒")
    void invalidTenantRejectedBeforeSignature() throws Exception {
        TenantFilter filter = new TenantFilter(() -> SECRET);
        String[] seen = new String[1];
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request("BAD ID", null), response, (req, res) -> seen[0] = "SHOULD_NOT_RUN");

        assertNull(seen[0]);
        assertTrue(response.getContentAsString().contains(String.valueOf(ErrorCode.TENANT_INVALID.getCode())),
                "非法租户要走 40005，与签名失败区分开：" + response.getContentAsString());
    }

    @Test
    @DisplayName("密钥来源可注入：默认构造读环境变量，不硬编码任何默认值")
    void secretComesFromEnvironment() {
        // 默认构造不抛异常即可；真正的取值在 doFilter 时才发生
        TenantFilter fromEnv = new TenantFilter();
        // 未设置环境变量时签名校验必然失败（本机不保证有 TENANT_HMAC_SECRET）
        String envSecret = System.getenv(TenantSignature.SECRET_ENV);
        assertNull(TenantSignature.sign(envSecret, TENANT),
                "若本机设了这个环境变量，这条断言需要改为显式断言签名非空");
    }

    private static MockHttpServletRequest request(String tenant, String signature) {
        return new MockHttpServletRequest() {
            @Override
            public String getHeader(String name) {
                if (TenantFilter.TENANT_HEADER.equalsIgnoreCase(name)) {
                    return tenant;
                }
                if (TenantFilter.SIGNATURE_HEADER.equalsIgnoreCase(name)) {
                    return signature;
                }
                return null;
            }
        };
    }
}