package com.campus.notify.ws;

import com.campus.notify.common.BizException;
import com.campus.notify.common.ErrorCode;
import com.campus.notify.config.NotifyProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;

/**
 * WebSocket 握手用的 JWT 校验。
 *
 * <p>契约 §7.1 要求复用 auth 校验逻辑走 Redis 缓存不查库。这里只做本地验签
 * + 过期判断：签名密钥与 auth-service 共享同一环境变量，因此本地验签结果等价于
 * 查一次 auth 的 token 表；不查库是因为握手可能瞬间涌入上百个连接，
 * 每个都打一次 auth-service 会把登录接口本身拖慢。
 *
 * <p>已知取舍：密钥轮换后旧 token 仍能通过本地验签直到过期。项目规模下
 * token 有效期 2h，可接受；生产环境应改为校验 Redis 黑名单（登出场景已由网关拦截）。
 */
@Component
public class JwtVerifier {

    private static final Logger log = LoggerFactory.getLogger(JwtVerifier.class);

    private final NotifyProperties props;
    private volatile SecretKey key;

    public JwtVerifier(NotifyProperties props) {
        this.props = props;
    }

    private SecretKey key() {
        if (key == null) {
            String secret = props.getJwt().getSecret();
            if (secret == null || secret.isBlank()) {
                // 密钥缺失时明确报错，而不是用一个默认密钥"看起来能跑"
                throw new BizException(ErrorCode.UNAUTHORIZED, "JWT 密钥未配置（NOTIFY_JWT_SECRET）");
            }
            byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
            if (bytes.length < 32) {
                throw new BizException(ErrorCode.UNAUTHORIZED, "JWT 密钥长度不足 32 字节，HS256 要求至少 256 位");
            }
            key = Keys.hmacShaKeyFor(bytes);
        }
        return key;
    }

    /**
     * 校验 token 并返回用户 id。
     *
     * @param token query 参数里的裸 JWT（不含 "Bearer " 前缀）
     * @return 用户 id（JWT 的 sub 字段）
     * @throws BizException 30001 token 无效或过期
     */
    public long verifyAndGetUserId(String token) {
        if (token == null || token.isBlank()) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "缺少 token");
        }
        String raw = token.startsWith("Bearer ") ? token.substring(7) : token;
        try {
            Claims claims = Jwts.parserBuilder()
                    .setSigningKey(key())
                    .requireIssuer(props.getJwt().getIssuer())
                    .build()
                    .parseClaimsJws(raw)
                    .getBody();
            String sub = claims.getSubject();
            if (sub == null || sub.isBlank()) {
                throw new BizException(ErrorCode.UNAUTHORIZED, "token 缺少 sub");
            }
            return Long.parseLong(sub);
        } catch (BizException e) {
            throw e;
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "token 的 sub 不是合法用户 id");
        } catch (Exception e) {
            log.debug("JWT 校验失败：{}", e.getMessage());
            throw new BizException(ErrorCode.UNAUTHORIZED, "token 无效或已过期");
        }
    }
}
