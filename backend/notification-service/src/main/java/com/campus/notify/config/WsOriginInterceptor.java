package com.campus.notify.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

/**
 * 按 {@link WsOriginPolicy} 校验握手来源。
 *
 * <p>为什么不用 {@code setAllowedOriginPatterns} 就完事：那套判定的默认值随框架版本变化，
 * 配置为空时到底是"全拒"还是"全放"要靠读框架源码确认，且无法在无 Spring 上下文的单测里钉住。
 * 这里显式判定并返回 403，行为与日志都可测。
 */
public class WsOriginInterceptor implements HandshakeInterceptor {

    private static final Logger log = LoggerFactory.getLogger(WsOriginInterceptor.class);

    private final WsOriginPolicy policy;

    public WsOriginInterceptor(WsOriginPolicy policy) {
        this.policy = policy;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String origin = request.getHeaders().getOrigin();
        if (policy.isAllowed(origin)) {
            return true;
        }
        log.warn(policy.describeDenial(origin));
        response.setStatusCode(HttpStatus.FORBIDDEN);
        return false;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // 握手后无需处理
    }
}
