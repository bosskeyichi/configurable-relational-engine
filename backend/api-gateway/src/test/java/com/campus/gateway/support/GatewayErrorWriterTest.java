package com.campus.gateway.support;

import com.campus.common.api.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关错误输出单测：HTTP 状态与契约错误码必须一致（API 契约 §0.5）。
 */
class GatewayErrorWriterTest {

    private final GatewayErrorWriter writer = new GatewayErrorWriter(new ObjectMapper());

    @Test
    @DisplayName("未登录返回 401 + 20001")
    void unauthorized() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me"));
        writer.write(exchange, ErrorCode.UNAUTHORIZED, "trace-1").block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(body(exchange)).contains("\"code\":20001").contains("trace-1");
    }

    @Test
    @DisplayName("Token 过期返回 401 + 20002")
    void tokenExpired() {
        ServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me"));
        writer.write(exchange, ErrorCode.TOKEN_EXPIRED, "trace-2").block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(body(exchange)).contains("20002");
    }

    @Test
    @DisplayName("黑名单命中返回 401 + 20003")
    void revoked() {
        ServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/users/me"));
        writer.write(exchange, ErrorCode.TOKEN_REVOKED, "trace-3").block();
        assertThat(body(exchange)).contains("20003");
    }

    @Test
    @DisplayName("角色无权返回 403 + 30001")
    void forbidden() {
        ServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/admin/users"));
        writer.write(exchange, ErrorCode.ROLE_FORBIDDEN, "trace-4").block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(body(exchange)).contains("30001");
    }

    private static String body(MockServerWebExchange exchange) {
        return exchange.getResponse().getBodyAsString().block();
    }

    private static String body(ServerWebExchange exchange) {
        return ((MockServerWebExchange) exchange).getResponse().getBodyAsString().block();
    }
}
