package com.campus.graph.common;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Map;

/**
 * 全局异常处理：所有异常都收敛为 {code, msg}，HTTP 状态保持 200（前端按 code 判断），
 * 与 docs/API契约.md §0.2 的契约一致。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public R<Map<String, Object>> handleBiz(BizException e, HttpServletRequest req) {
        log.warn("业务异常 {} {} -> {} {}", req.getMethod(), req.getRequestURI(), e.getCode(), e.getMessage());
        // 有结构化明细就随 data 返回（42901 的维度/当前值/上限），没有则保持 data=null，
        // 前端按 code 分流的老逻辑不受影响。
        if (e.getDetails() != null && !e.getDetails().isEmpty()) {
            return new R<>(e.getCode(), e.getMessage(), e.getDetails());
        }
        return new R<>(e.getCode(), e.getMessage(), null);
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            BindException.class,
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            IllegalArgumentException.class
    })
    public R<Void> handleParam(Exception e) {
        return R.fail(ErrorCode.PARAM_INVALID.getCode(), ErrorCode.PARAM_INVALID.getMsg() + "：" + e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.OK)
    public R<Void> handleOther(Exception e, HttpServletRequest req) {
        log.error("未捕获异常 {} {}", req.getMethod(), req.getRequestURI(), e);
        return R.fail(ErrorCode.INTERNAL_ERROR);
    }
}
