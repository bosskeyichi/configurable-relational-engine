package com.campus.ai.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/** 全局异常处理：按 API 契约 §0.5 映射错误码与 HTTP 状态。 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<Map<String, Object>> handleBiz(BizException e) {
        int code = e.getErrorCode().getCode();
        log.warn("业务异常 code={} msg={} traceId={}", code, e.getMessage(), TraceContext.current());
        return ResponseEntity.status(statusOf(code)).body(ApiResponse.fail(code, e.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class})
    public ResponseEntity<Map<String, Object>> handleParam(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.fail(ErrorCode.PARAM_INVALID.getCode(), e.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleOther(Exception e) {
        log.error("未预期异常 traceId={}", TraceContext.current(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.fail(ErrorCode.INTERNAL.getCode(), ErrorCode.INTERNAL.getMessage()));
    }

    private HttpStatus statusOf(int code) {
        return switch (code) {
            case 10001 -> HttpStatus.BAD_REQUEST;
            case 30001, 30002 -> HttpStatus.FORBIDDEN;
            case 40002, 60004 -> HttpStatus.NOT_FOUND;
            case 60001 -> HttpStatus.SERVICE_UNAVAILABLE;
            case 60002 -> HttpStatus.UNPROCESSABLE_ENTITY;
            case 60003 -> HttpStatus.GATEWAY_TIMEOUT;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }
}
