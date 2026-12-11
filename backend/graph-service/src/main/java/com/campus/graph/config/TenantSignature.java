package com.campus.graph.config;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * {@code X-Tenant-Id} 的服务间签名（HMAC-SHA256，输出小写十六进制）。
 *
 * <p>为什么需要它：{@code X-Tenant-Id} 由网关注入，但服务端口如果被直连，
 * 这个头就是客户端随便写的。加了签名之后，没有密钥就伪造不出可被接受的租户，
 * 绕网关改租户这条路被堵死。
 *
 * <p><b>密钥只从环境变量取</b>（{@code TENANT_HMAC_SECRET}），代码里不留默认值。
 * 留默认值等于把密钥写进了仓库，签名的意义归零。
 *
 * <p>签名覆盖的内容就是租户 id 本身。不把时间戳/路径纳入签名，是因为这层要防的是
 * "伪造租户身份"，不是重放——重放已由 JWT 过期与网关鉴权覆盖，混进来只会让两端
 * 计算口径不一致。
 *
 * <p>比对用 {@link MessageDigest#isEqual}：普通字符串比较会在第一个不同字节提前返回，
 * 时间差可以被用来逐字节试出签名。
 */
public final class TenantSignature {

    /** 存放签名密钥的环境变量名。禁止在配置文件或代码里设默认值。 */
    public static final String SECRET_ENV = "TENANT_HMAC_SECRET";

    private static final String ALGORITHM = "HmacSHA256";

    private TenantSignature() {
    }

    /** 计算签名；密钥为空返回 null（调用方据此判定"服务端没配密钥"）。 */
    public static String sign(String secret, String tenantId) {
        if (secret == null || secret.isBlank() || tenantId == null) {
            return null;
        }
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(tenantId.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            // 算法在 JDK 里必然存在，走到这里是环境异常；抛出去比返回 null 更不容易被误读成"密钥没配"
            throw new IllegalStateException("HMAC 计算失败", e);
        }
    }

    /** 校验签名。密钥或签名缺失一律视为不通过，不做"没有签名就放行"的降级。 */
    public static boolean verify(String secret, String tenantId, String signature) {
        String expected = sign(secret, tenantId);
        if (expected == null || signature == null || signature.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
    }
}
