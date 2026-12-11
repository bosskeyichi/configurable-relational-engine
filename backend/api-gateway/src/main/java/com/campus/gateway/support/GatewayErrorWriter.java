package com.campus.gateway.support;

import com.campus.common.api.ErrorCode;
import com.campus.common.api.R;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

/**
 * 网关错误输出：统一响应体 + 契约错误码 + 对应 HTTP 状态（契约 §0.5）。
 */
@Component
public class GatewayErrorWriter {

    private final ObjectMapper objectMapper;

    public GatewayErrorWriter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Mono<Void> write(ServerWebExchange exchange, ErrorCode errorCode, String traceId) {
        return write(exchange, errorCode, traceId, errorCode.getMessage());
    }

    public Mono<Void> write(ServerWebExchange exchange, ErrorCode errorCode, String traceId, String message) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.empty();
        }
        R<Void> body = R.fail(errorCode, message);
        body.setTraceId(traceId);
        HttpStatus status = HttpStatus.resolve(errorCode.getHttpStatus());
        exchange.getResponse().setStatusCode(status == null ? HttpStatus.UNAUTHORIZED : status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (Exception e) {
            bytes = ("{\"code\":" + errorCode.getCode() + "}").getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(bytes);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }
}
