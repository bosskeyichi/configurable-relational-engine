package com.campus.common.api;

/**
 * 全局错误码（API 契约 §0.5，冻结）。
 *
 * <p>分段：1xxx 参数、2xxx 认证、3xxx 授权、4xxx 业务、5xxx 依赖、6xxx AI。
 */
public enum ErrorCode {

    SUCCESS(0, 200, "success"),

    PARAM_INVALID(10001, 400, "参数校验失败"),
    BODY_UNREADABLE(10002, 400, "请求体解析失败"),
    PAGE_INVALID(10003, 400, "分页参数非法"),

    UNAUTHORIZED(20001, 401, "未登录或凭证缺失"),
    TOKEN_EXPIRED(20002, 401, "Token 已过期"),
    TOKEN_REVOKED(20003, 401, "Token 已失效"),
    ACCOUNT_LOCKED(20004, 423, "账号已锁定"),
    ACCOUNT_DISABLED(20005, 403, "账号已禁用"),
    BAD_CREDENTIALS(20006, 401, "账号或密码错误"),

    ROLE_FORBIDDEN(30001, 403, "角色无权访问"),
    DATA_SCOPE_FORBIDDEN(30002, 403, "数据范围越权"),
    /**
     * 内部接口令牌缺失或错误。
     *
     * <p>与 30001 的区别：30001 是"你是登录用户但没有这个角色"，
     * 30003 是"这个端点只接受内部调用，身份与角色都不相关"。
     * 用 403 而不是 401：调用方可能已经登录，问题不是没凭证，而是入口不对。
     */
    INTERNAL_TOKEN_INVALID(30003, 403, "内部接口令牌无效"),

    ACCOUNT_EXISTS(40001, 200, "学号/工号已存在"),
    STUDENT_NOT_FOUND(40002, 404, "学生不存在"),
    COURSE_NOT_FOUND(40003, 404, "课程不存在"),
    WARNING_NOT_FOUND(40004, 404, "预警记录不存在"),
    STATE_CONFLICT(40005, 409, "状态流转非法"),
    QUOTA_EXCEEDED(40006, 429, "上传配额超限"),
    FILE_TYPE_UNSUPPORTED(40007, 400, "文件类型不支持"),
    FILE_TOO_LARGE(40008, 413, "文件过大"),
    EXPORT_TOO_MANY(40009, 409, "导出任务过多"),

    DOWNSTREAM_UNAVAILABLE(50001, 503, "下游服务不可用"),
    RATE_LIMITED(50002, 429, "触发限流"),
    CIRCUIT_OPEN(50003, 503, "熔断降级"),
    CALL_TIMEOUT(50004, 504, "调用超时"),

    AI_UNAVAILABLE(60001, 503, "AI 模型不可用"),
    AI_SQL_REJECTED(60002, 422, "生成的 SQL 未通过安全校验"),
    AI_TIMEOUT(60003, 504, "推理超时"),
    PORTRAIT_NOT_READY(60004, 404, "画像数据未就绪");

    private final int code;
    private final int httpStatus;
    private final String message;

    ErrorCode(int code, int httpStatus, String message) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public int getCode() {
        return code;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getMessage() {
        return message;
    }
}
