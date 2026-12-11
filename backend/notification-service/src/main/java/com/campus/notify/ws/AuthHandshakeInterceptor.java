package com.campus.notify.ws;

import com.campus.notify.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;

/**
 * 握手期 JWT 校验（契约 §7.1：token 走 query 参数）。
 *
 * <p>为什么在握手阶段校验而不是建连后发消息校验：WebSocket 一旦完成升级（HTTP 101），
 * 服务端再想拒绝就只能靠关闭连接，客户端会先看到"连接成功又立刻断开"，
 * 表现为无限重连。握手期返回 401 能让前端一次性拿到明确原因。
 */
@Component
public class AuthHandshakeInterceptor implements HandshakeInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AuthHandshakeInterceptor.class);

    private final JwtVerifier jwtVerifier;

    public AuthHandshakeInterceptor(JwtVerifier jwtVerifier) {
        this.jwtVerifier = jwtVerifier;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String token = UriComponentsBuilder.fromUri(request.getURI())
                .build().getQueryParams().getFirst("token");
        try {
            long userId = jwtVerifier.verifyAndGetUserId(token);
            attributes.put(NotifyWebSocketHandler.ATTR_USER_ID, userId);
            return true;
        } catch (BizException e) {
            log.info("拒绝 WebSocket 握手：{}", e.getMessage());
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // 无需处理
    }
}
