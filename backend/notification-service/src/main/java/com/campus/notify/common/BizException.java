package com.campus.notify.common;

/** 受控业务异常，由 GlobalExceptionHandler 统一转换为 {code,msg}。 */
public class BizException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int code;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMsg());
        this.code = errorCode.getCode();
    }

    public BizException(ErrorCode errorCode, String detail) {
        super(errorCode.getMsg() + "：" + detail);
        this.code = errorCode.getCode();
    }

    public int getCode() {
        return code;
    }
}
