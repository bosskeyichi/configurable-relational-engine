package com.campus.analytics.common;

/**
 * 错误码，取值限定在 docs/API契约.md §0.5「错误码总表」范围内。
 * 本服务只用到参数、权限、导出并发与内部错误四类，其余码留给对应服务，避免语义漂移。
 */
public enum ErrorCode {

    PARAM_INVALID(10001, "参数校验失败"),
    UNAUTHORIZED(20001, "未登录或凭证缺失"),
    ROLE_FORBIDDEN(30001, "角色无权访问"),
    EXPORT_BUSY(40009, "导出任务过多"),
    UPSTREAM_UNAVAILABLE(50001, "下游服务不可用"),
    INTERNAL(99999, "服务器内部错误");

    private final int code;
    private final String message;

    ErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }
}
