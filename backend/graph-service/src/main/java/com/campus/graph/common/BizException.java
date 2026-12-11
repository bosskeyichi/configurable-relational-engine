package com.campus.graph.common;

/**
 * 受控业务异常，由 GlobalExceptionHandler 统一转成 {code,msg}。
 *
 * <p>可选的 {@link #getDetails()} 携带结构化明细，随响应体的 {@code data} 一起返回。
 * 为什么需要它：42901 这类码有三个维度共用（场景数/节点数/事件速率），只给一句话时
 * 前端无法据此给出不同的引导文案，用户也不知道该等多久；排查还得翻后端日志去猜撞了哪个维度。
 */
public class BizException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int code;
    /** 结构化明细，可为空。键名由抛出方与 API 契约约定，禁止随手加键。 */
    private final java.util.Map<String, Object> details;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMsg());
        this.code = errorCode.getCode();
        this.details = null;
    }

    public BizException(ErrorCode errorCode, String detail) {
        super(errorCode.getMsg() + "：" + detail);
        this.code = errorCode.getCode();
        this.details = null;
    }

    public BizException(int code, String msg) {
        super(msg);
        this.code = code;
        this.details = null;
    }

    private BizException(ErrorCode errorCode, String detail, java.util.Map<String, Object> details) {
        super(errorCode.getMsg() + "：" + detail);
        this.code = errorCode.getCode();
        this.details = details;
    }

    /**
     * 带结构化明细的业务异常。
     *
     * <p>明细里同时放维度与数值：调用方按 {@code dimension} 分流文案，按
     * {@code current} / {@code limit} 说明差距，不需要再解析消息文本。
     */
    public static BizException of(ErrorCode errorCode, String detail, java.util.Map<String, Object> details) {
        return new BizException(errorCode, detail, details);
    }

    public int getCode() {
        return code;
    }

    /** 结构化明细；没有则为 null。 */
    public java.util.Map<String, Object> getDetails() {
        return details;
    }
}
