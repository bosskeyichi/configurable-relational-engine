package com.campus.analytics.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理。业务错误返回 HTTP 200 + 业务 code（§3.1「业务错误 200+code」），
 * 只有参数/越权等契约明确要求的状态码才改 HTTP 状态。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException e) {
        ErrorCode ec = e.getErrorCode();
        HttpStatus status = switch (ec) {
            case UNAUTHORIZED -> HttpStatus.UNAUTHORIZED;
            case ROLE_FORBIDDEN -> HttpStatus.FORBIDDEN;
            case PARAM_INVALID -> HttpStatus.BAD_REQUEST;
            default -> HttpStatus.OK;
        };
        // 用 BizException 自带的 message 覆盖通用文案：通用文案只说「参数校验失败」，
        // 而调用方需要知道是「缺少 X-Task-Id 头」还是「导出文件不存在或已过期」。
        // 只在 message 非空时覆盖——BizException 有无 message 的构造器，空值时不覆盖，
        // 保留错误码的通用文案。
        // 只对 BizException 这么做：handleParam 与 handleOther 的具体 message 可能含
        // 内部路径或堆栈片段，透给客户端是信息泄露。
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return ResponseEntity.status(status).body(ApiResponse.fail(ec));
        }
        return ResponseEntity.status(status).body(ApiResponse.fail(ec.getCode(), message));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, MissingServletRequestParameterException.class,
            IllegalArgumentException.class})
    public ResponseEntity<ApiResponse<Void>> handleParam(Exception e) {
        String message = annotationMessage(e);
        if (message == null) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(ApiResponse.fail(ErrorCode.PARAM_INVALID));
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.fail(ErrorCode.PARAM_INVALID.getCode(), message));
    }

    /**
     * 取出 {@code @NotBlank} / {@code @Pattern} 注解上写好的中文文案。
     *
     * <h3>为什么只取注解 message，不取异常自身的 message</h3>
     * 注解里的文案是<b>面向调用方写好的</b>（「reportType 不在白名单内」），
     * 而 {@code MethodArgumentNotValidException.getMessage()} 是 Spring 拼的调试串，
     * 含方法签名、参数名、类全限定名——透给客户端是内部信息泄露。
     *
     * <p>同样<b>不拼字段名</b>：字段名（{@code reportType}）已经写在文案里了，
     * 再拼一次会变成「reportType: reportType 不在白名单内」。
     *
     * <h3>边界</h3>
     * 只处理 {@link MethodArgumentNotValidException}。
     * {@code MissingServletRequestParameterException} 与 {@code IllegalArgumentException}
     * 的 message 可能含内部细节，继续走通用文案——这个边界由既有单测钉住。
     *
     * @return 注解文案；不是校验异常、或没有字段级文案时返回 null（调用方回落通用文案）
     */
    private static String annotationMessage(Exception e) {
        if (!(e instanceof MethodArgumentNotValidException ex)) {
            return null;
        }
        org.springframework.validation.FieldError fieldError = ex.getBindingResult().getFieldError();
        if (fieldError == null) {
            return null;
        }
        String message = fieldError.getDefaultMessage();
        return message == null || message.isBlank() ? null : message;
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleOther(Exception e) {
        // 只记消息与栈顶，避免把整段堆栈灌进日志淹没真正的上下文
        log.error("unhandled error: {}", e.getMessage(), e);
        return ResponseEntity.ok(ApiResponse.fail(ErrorCode.INTERNAL));
    }
}
