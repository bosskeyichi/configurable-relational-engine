package com.campus.common.exception;

import com.campus.common.api.ErrorCode;

/**
 * 业务异常：携带契约错误码与对应 HTTP 状态，由全局异常处理器统一转成 {@code R}。
 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public BizException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public int getHttpStatus() {
        return errorCode.getHttpStatus();
    }

    public static BizException of(ErrorCode errorCode) {
        return new BizException(errorCode);
    }
}
