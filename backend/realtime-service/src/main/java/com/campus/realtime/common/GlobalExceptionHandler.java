package com.campus.realtime.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理：所有异常按 API 契约统一响应体返回，HTTP 状态码按错误码表映射。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException e) {
        int code = e.getErrorCode().getCode();
        log.warn("业务异常 code={} msg={} traceId={}", code, e.getMessage(), TraceContext.current());
        return ResponseEntity.status(httpStatusOf(code)).body(ApiResponse.fail(code, e.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class, IllegalArgumentException.class})
    public ResponseEntity<ApiResponse<Void>> handleParam(Exception e) {
        log.warn("参数校验失败: {} traceId={}", e.getMessage(), TraceContext.current());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.fail(ErrorCode.PARAM_INVALID.getCode(), ErrorCode.PARAM_INVALID.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleOther(Exception e) {
        log.error("未预期异常 traceId={}", TraceContext.current(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.fail(ErrorCode.INTERNAL.getCode(), ErrorCode.INTERNAL.getMessage()));
    }

    private HttpStatus httpStatusOf(int code) {
        switch (code) {
            case 10001:
            case 10002:
                return HttpStatus.BAD_REQUEST;
            case 20001:
                return HttpStatus.UNAUTHORIZED;
            case 30001:
            case 30002:
            case 30003:
                return HttpStatus.FORBIDDEN;
            case 40002:
            case 40004:
                return HttpStatus.NOT_FOUND;
            case 40005:
                return HttpStatus.CONFLICT;
            case 50002:
                return HttpStatus.TOO_MANY_REQUESTS;
            case 50001:
                return HttpStatus.SERVICE_UNAVAILABLE;
            case 60001:
                return HttpStatus.SERVICE_UNAVAILABLE;
            default:
                return HttpStatus.INTERNAL_SERVER_ERROR;
        }
    }
}
