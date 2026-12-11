package com.campus.notify.common;

/**
 * 通知服务错误码。取值遵循 docs/API契约.md 全局错误码约定，
 * 4xxxx 为参数/权限类，6xxxx 为依赖不可用类。
 */
public enum ErrorCode {

    OK(0, "ok"),

    PARAM_INVALID(40001, "参数不合法"),

    /** 目标不存在：消息 id 不存在或不属于当前用户 */
    NOT_FOUND(40002, "目标不存在"),

    /** 未登录或 token 无效 */
    UNAUTHORIZED(30001, "未登录或登录已过期"),

    /** 越权：试图读/改别人的消息 */
    NO_PERMISSION(30002, "无权限访问该资源"),

    /** 内部调用令牌错误 */
    INTERNAL_TOKEN_INVALID(30003, "内部接口令牌无效"),

    /** WebSocket 连接数达到上限 */
    WS_CONNECTION_LIMIT(60010, "WebSocket 连接数已达上限"),

    /** 模板不存在 */
    TEMPLATE_NOT_FOUND(60011, "消息模板不存在"),

    /** Redis 不可用（未读数降级为查库） */
    REDIS_UNAVAILABLE(60012, "缓存不可用"),

    INTERNAL_ERROR(50000, "服务内部错误");

    private final int code;
    private final String msg;

    ErrorCode(int code, String msg) {
        this.code = code;
        this.msg = msg;
    }

    public int getCode() {
        return code;
    }

    public String getMsg() {
        return msg;
    }
}
