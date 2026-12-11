package com.campus.gateway.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * 为 {@code X-Tenant-Id} 生成服务间签名（HMAC-SHA256，小写十六进制）。
 *
 * <p>下游 graph-service 用同一算法校验，密钥同取自环境变量 {@code TENANT_HMAC_SECRET}。
 * 两侧各有一份实现而不是共享一个类：graph-service 不依赖 campus-common，
 * 为一个十几行的纯函数给它加模块依赖不划算。代价是口径可能漂移，
 * 对策是两侧测试都钉同一个固定向量（见 {@code TenantHeaderSignerTest} 与
 * {@code TenantSignatureTest}），任何一侧改了算法或编码方式都会当场变红。
 *
 * <p>密钥不设默认值：默认值一旦写进代码，签名就只是"看起来有"。
 * 未配置时网关不打这个头，下游会拒绝非默认租户的请求——这是刻意的失败方向，
 * 配错密钥应该立刻暴露，而不是静默放行。
 */
public final class TenantHeaderSigner {

    /** 签名密钥环境变量名，与 graph-service 共用。 */
    public static final String SECRET_ENV = "TENANT_HMAC_SECRET";

    private static final String ALGORITHM = "HmacSHA256";

    private TenantHeaderSigner() {
    }

    public static String sign(String secret, String tenantId) {
        if (secret == null || secret.isBlank() || tenantId == null) {
            return null;
        }
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(tenantId.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC 计算失败", e);
        }
    }

    public static boolean verify(String secret, String tenantId, String signature) {
        String expected = sign(secret, tenantId);
        if (expected == null || signature == null || signature.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
    }
}
