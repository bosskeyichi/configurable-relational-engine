package com.campus.notify.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;

import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 握手来源拦截器：拒绝时必须回 403 且不继续握手。
 *
 * <p>为什么单独测：{@link WsOriginPolicy} 只证明"判定结果对不对"，
 * 证明不了"判定为拒绝时握手真的被拦下"。两者之间隔着拦截器，
 * 返回值写错（例如忘了 return false）时策略测试全绿，线上却仍然建连。
 */
class WsOriginInterceptorTest {

    private static ServerHttpRequest requestWithOrigin(String origin) {
        ServerHttpRequest request = mock(ServerHttpRequest.class);
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        if (origin != null) {
            headers.setOrigin(origin);
        }
        when(request.getHeaders()).thenReturn(headers);
        return request;
    }

    @Test
    @DisplayName("允许来源：握手放行，不写响应状态")
    void allowedOriginPasses() {
        WsOriginInterceptor interceptor = new WsOriginInterceptor(
                new WsOriginPolicy(List.of("http://192.168.1.20:5173")));
        ServerHttpResponse response = mock(ServerHttpResponse.class);

        boolean proceed = interceptor.beforeHandshake(
                requestWithOrigin("http://192.168.1.20:5173"), response,
                mock(WebSocketHandler.class), new HashMap<>());

        assertThat(proceed).isTrue();
        verify(response, org.mockito.Mockito.never()).setStatusCode(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("未配置来源时浏览器握手被拒：返回 false 且响应 403")
    void unconfiguredOriginRejected() {
        WsOriginInterceptor interceptor = new WsOriginInterceptor(new WsOriginPolicy(List.of()));
        ServerHttpResponse response = mock(ServerHttpResponse.class);

        boolean proceed = interceptor.beforeHandshake(
                requestWithOrigin("http://192.168.1.20:5173"), response,
                mock(WebSocketHandler.class), new HashMap<>());

        assertThat(proceed).as("拒绝时必须中止握手").isFalse();
        verify(response).setStatusCode(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("非浏览器客户端（无 Origin）放行：服务端脚本与移动端不走浏览器同源策略")
    void noOriginPasses() {
        WsOriginInterceptor interceptor = new WsOriginInterceptor(new WsOriginPolicy(List.of()));
        ServerHttpResponse response = mock(ServerHttpResponse.class);

        assertThat(interceptor.beforeHandshake(requestWithOrigin(null), response,
                mock(WebSocketHandler.class), new HashMap<>())).isTrue();
    }
}
