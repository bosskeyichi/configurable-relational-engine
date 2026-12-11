package com.campus.realtime.common;

/**
 * 错误码（严格取自 docs/API契约.md §0.5「错误码总表」，不得自增自改）。
 */
public enum ErrorCode {

    PARAM_INVALID(10001, "参数校验失败"),
    UNAUTHORIZED(20001, "未登录或凭证缺失"),
    ROLE_FORBIDDEN(30001, "角色无权访问"),
    SCOPE_FORBIDDEN(30002, "数据范围越权"),
    /**
     * 内部接口令牌缺失或错误。
     *
     * <p>与 30001 的区别：30001 是"你是登录用户但没有这个角色"，30003 是"这个端点只接受
     * 内部调用或管理员"。轨迹重跑会写告警仓储，属运维动作，不能靠登录身份进入。
     * 用 403 而不是 401：调用方可能已经登录，问题不是没凭证，而是入口不对。
     */
    INTERNAL_TOKEN_INVALID(30003, "内部接口令牌无效"),
    STUDENT_NOT_FOUND(40002, "学生不存在"),
    WARNING_NOT_FOUND(40004, "预警记录不存在"),
    STATE_ILLEGAL(40005, "状态流转非法"),
    UPSTREAM_UNAVAILABLE(50001, "下游服务不可用"),
    RATE_LIMITED(50002, "触发限流"),
    AI_MODEL_UNAVAILABLE(60001, "AI 模型不可用"),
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
