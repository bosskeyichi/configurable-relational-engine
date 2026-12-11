package com.campus.gateway.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 网关侧租户签名器。
 *
 * <p>与 graph-service 的 {@code TenantSignatureTest} 共用同一个固定向量：
 * 两侧各有一份实现（graph-service 不依赖 campus-common），口径漂移只能靠
 * 两侧钉同一个期望值来发现。改算法、改编码、改大小写任何一处，这边会先红。
 */
class TenantHeaderSignerTest {

    /** 与 graph-service 侧完全一致的固定向量。 */
    private static final String SECRET = "test-secret";
    private static final String TENANT = "t2";
    private static final String EXPECTED =
            "be435e44ecc9c38f1af9c41209ee57f59ce8fcbf7a0cb7ef7785c96d92c5c225";

    @Test
    @DisplayName("固定向量与 graph-service 侧一致")
    void matchesSharedVector() {
        assertEquals(EXPECTED, TenantHeaderSigner.sign(SECRET, TENANT));
    }

    @Test
    @DisplayName("密钥未配置：不打签名，下游据此拒绝非默认租户")
    void noSecretProducesNoSignature() {
        assertNull(TenantHeaderSigner.sign(null, TENANT));
        assertNull(TenantHeaderSigner.sign("", TENANT));
        assertNull(TenantHeaderSigner.sign("  ", TENANT));
        assertNull(TenantHeaderSigner.sign(SECRET, null));
        // 不返回空串：空串会被下游当成"有签名但不对"，与"没签名"是不同的排查方向
        assertFalse("".equals(TenantHeaderSigner.sign(null, TENANT)));
    }

    @Test
    @DisplayName("校验：换密钥/换租户/缺失一律不通过")
    void verifyRejectsMismatch() {
        assertTrue(TenantHeaderSigner.verify(SECRET, TENANT, EXPECTED));
        assertFalse(TenantHeaderSigner.verify("other", TENANT, EXPECTED));
        assertFalse(TenantHeaderSigner.verify(SECRET, "t3", EXPECTED));
        assertFalse(TenantHeaderSigner.verify(SECRET, TENANT, null));
    }

    @Test
    @DisplayName("签名不泄露密钥：只输出十六进制摘要")
    void signatureIsHexDigestOnly() {
        String sig = TenantHeaderSigner.sign(SECRET, TENANT);
        assertTrue(sig.matches("[0-9a-f]{64}"), "应是 64 位小写十六进制：" + sig);
        assertFalse(sig.contains(SECRET), "签名里不能出现密钥原文");
    }
}
