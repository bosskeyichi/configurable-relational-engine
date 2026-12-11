package com.campus.common.jwt;

import com.campus.common.auth.DataScope;
import com.campus.common.auth.UserPrincipal;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * JWT 签发与解析（HS256）。网关校验 {@code access} 令牌，auth-service 签发并解析 {@code refresh} 令牌。
 *
 * <p>claims 契约：{@code sub=userId}、{@code account}、{@code name}、{@code roles}、{@code perms}、
 * {@code scope}、{@code type=access|refresh}、{@code jti}、{@code iss}、{@code iat}、{@code exp}。
 */
public class JwtTokenProvider {

    public static final String CLAIM_ACCOUNT = "account";
    /**
     * 学号（学生业务主键）。只有账号表里登记了映射才签发；没有这个 claim 就是「未绑定」，
     * 下游不得用 account 或 sub 顶替（A-03 的成因正是这种顶替）。
     */
    public static final String CLAIM_STUDENT_ID = "studentId";
    public static final String CLAIM_NAME = "name";
    public static final String CLAIM_ROLES = "roles";
    public static final String CLAIM_PERMS = "perms";
    public static final String CLAIM_SCOPE = "scope";
    /** 账号所属场景。缺省即「未绑定」，按全局当前场景处理（管理员跨场景）。 */
    public static final String CLAIM_SCENE_ID = "sceneId";
    public static final String CLAIM_TYPE = "type";
    public static final String TYPE_ACCESS = "access";
    public static final String TYPE_REFRESH = "refresh";

    private static final Logger log = LoggerFactory.getLogger(JwtTokenProvider.class);

    private final JwtProperties properties;
    /** 主密钥：只用于签发。 */
    private final SecretKey key;
    /**
     * 验签密钥表：主密钥在前，旧密钥在后。
     *
     * <p>签发只认主密钥，验签接受全部——这是平滑轮换的标准做法。
     * 若只保留主密钥，轮换瞬间所有未过期令牌全部失效，用户被强制下线；
     * 若旧密钥也参与签发，轮换就没有确定的新旧边界，退役时间无法判断。
     */
    private final java.util.List<SecretKey> verifyKeys;

    /**
     * 构造即校验：配置不合法时<b>启动失败</b>，不是告警后继续跑。
     *
     * <p>为什么必须失败而不是警告：JWT 密钥是整个鉴权体系的信任根。用弱密钥或空密钥
     * 跑起来的服务，所有功能看起来都正常——登录成功、令牌能验、页面能开——
     * 唯一的区别是任何人都能伪造令牌。这种"看起来正常"的失败是最难发现的，
     * 所以宁可在启动期炸掉。
     *
     * <p>空值的来源不止一种：没配 {@code JWT_SECRET}、配了空串、Nacos 上的键被删、
     * 环境变量名拼错。四者对代码来说是同一个现象，对运维是四种不同的事，
     * 所以错误消息里把"该从哪里配"写全，而不是只说"secret 为空"。
     */
    public JwtTokenProvider(JwtProperties properties) {
        this.properties = properties;
        String secret = properties.getSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "campus.jwt.secret 未配置，服务拒绝启动。"
                            + "必须通过环境变量 JWT_SECRET 或 Nacos 配置 campus.jwt.secret 提供"
                            + "（长度 ≥32 字节）。"
                            + "刻意不提供默认密钥：仓库里的默认值等于公开的伪造令牌能力，"
                            + "且会让漏配环境静默用弱密钥跑起来。");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalStateException("campus.jwt.secret 长度必须至少 32 字节（HS256 要求），"
                    + "当前 " + bytes.length + " 字节。请检查 JWT_SECRET 或 Nacos 配置 campus.jwt.secret。");
        }
        this.key = Keys.hmacShaKeyFor(bytes);

        java.util.List<SecretKey> keys = new java.util.ArrayList<>();
        keys.add(this.key);
        String previous = properties.getPreviousSecrets();
        if (previous != null && !previous.isBlank()) {
            for (String part : previous.split(",")) {
                String trimmed = part.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                byte[] prevBytes = trimmed.getBytes(StandardCharsets.UTF_8);
                if (prevBytes.length < 32) {
                    /* 旧密钥长度不足不阻断启动：它只用于验签，弱密钥的风险是
                     * 「可能被伪造出能通过校验的旧令牌」，但这类令牌本就只在该旧密钥
                     * 曾经生效的窗口内有效。记一条 WARN 让运维知道要清理，而不是
                     * 让整个服务因为一条待退役的配置起不来。 */
                    log.warn("JWT 旧密钥长度 {} 字节，低于 HS256 要求的 32 字节，已跳过该条", prevBytes.length);
                    continue;
                }
                if (trimmed.equals(secret)) {
                    // 与主密钥重复时跳过：同一把密钥在验签表里出现两次没有意义
                    continue;
                }
                keys.add(Keys.hmacShaKeyFor(prevBytes));
            }
        }
        this.verifyKeys = java.util.List.copyOf(keys);
        if (this.verifyKeys.size() > 1) {
            log.info("JWT 验签密钥已装配 {} 把（1 主 + {} 旧），旧密钥仅验签不签发",
                    this.verifyKeys.size(), this.verifyKeys.size() - 1);
        }
    }

    /** 签发访问令牌。 */
    public String createAccessToken(UserPrincipal principal) {
        return createToken(principal, TYPE_ACCESS, properties.getAccessTokenTtlSeconds());
    }

    /** 签发刷新令牌。 */
    public String createRefreshToken(UserPrincipal principal) {
        return createToken(principal, TYPE_REFRESH, properties.getRefreshTokenTtlSeconds());
    }

    private String createToken(UserPrincipal p, String type, long ttlSeconds) {
        Date now = new Date();
        Date exp = new Date(now.getTime() + ttlSeconds * 1000L);
        Map<String, Object> claims = new HashMap<>(8);
        claims.put(CLAIM_ACCOUNT, p.getAccount());
        if (p.getStudentId() != null) {
            claims.put(CLAIM_STUDENT_ID, p.getStudentId());
        }
        claims.put(CLAIM_NAME, p.getName());
        claims.put(CLAIM_ROLES, p.getRoles());
        claims.put(CLAIM_PERMS, p.getPermissions());
        claims.put(CLAIM_SCOPE, p.getScope() == null ? DataScope.SELF.toScopeString() : p.getScope().toScopeString());
        if (p.getSceneId() != null && !p.getSceneId().isBlank()) {
            claims.put(CLAIM_SCENE_ID, p.getSceneId());
        }
        claims.put(CLAIM_TYPE, type);
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(String.valueOf(p.getUserId()))
                .issuer(properties.getIssuer())
                .claims(claims)
                .issuedAt(now)
                .expiration(exp)
                .signWith(key)
                .compact();
    }

    /**
     * 校验签名与过期并取回 claims。
     *
     * @throws JwtException 签名错误或已过期（调用方据此返回 20002/20001）
     */
    public Claims parse(String token) {
        /* 按「主密钥 → 旧密钥」顺序逐个试。
         * 全部失败时抛最后一次的异常：调用方只看「验不过」这个结论，
         * 具体是哪把密钥失败属于内部细节，不该泄漏到错误响应里。
         * 轮换窗口内旧密钥只在验签表里，不会参与签发，所以新令牌一定能被主密钥验过。 */
        JwtException last = null;
        for (SecretKey candidate : verifyKeys) {
            try {
                return Jwts.parser().verifyWith(candidate).build().parseSignedClaims(token).getPayload();
            } catch (JwtException e) {
                last = e;
            }
        }
        if (last != null) {
            throw last;
        }
        throw new JwtException("令牌校验失败：没有可用的验签密钥");
    }

    /** 容错解析，失败返回 null。 */
    public Claims parseQuietly(String token) {
        try {
            return parse(token);
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("JWT 解析失败: {}", e.getMessage());
            return null;
        }
    }

    /** 从 claims 还原业务身份。 */
    public UserPrincipal toPrincipal(Claims claims) {
        long userId = Long.parseLong(claims.getSubject());
        String account = claims.get(CLAIM_ACCOUNT, String.class);
        String name = claims.get(CLAIM_NAME, String.class);
        List<String> roles = stringList(claims.get(CLAIM_ROLES));
        List<String> perms = stringList(claims.get(CLAIM_PERMS));
        DataScope scope = DataScope.parse(claims.get(CLAIM_SCOPE, String.class));
        return new UserPrincipal(userId, account, studentIdClaim(claims), name, roles, perms, scope,
                claims.get(CLAIM_SCENE_ID, String.class));
    }

    /** 学号 claim：缺省或类型异常都按「未绑定」处理，不回退到 account/userId。 */
    private static Long studentIdClaim(Claims claims) {
        Object raw = claims.get(CLAIM_STUDENT_ID);
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException e) {
                log.warn("JWT studentId claim 非数字，按未绑定处理: {}", text);
                return null;
            }
        }
        return null;
    }

    private static List<String> stringList(Object raw) {
        if (raw instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    public String getJti(Claims claims) {
        return claims.getId();
    }

    public long getAccessTokenTtlSeconds() {
        return properties.getAccessTokenTtlSeconds();
    }

    public long getRefreshTokenTtlSeconds() {
        return properties.getRefreshTokenTtlSeconds();
    }

    public JwtProperties getProperties() {
        return properties;
    }
}
