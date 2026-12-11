package com.campus.graph.common;

import java.io.Serializable;

/**
 * 统一响应体，与 docs/API契约.md §0.2 约定一致：{code, message, data}。
 *
 * <p>字段名是 {@code message} 而不是 {@code msg}：契约 §0.2 冻结的是 message，
 * 其余四个服务也一直是 message。这里曾经叫 msg，前端按 message 取值时拿到 null，
 * 错误提示一直是空的——码对了但话说不出，排查时只能去翻后端日志。
 */
public class R<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    private int code;
    private String message;
    private T data;

    public R() {
    }

    public R(int code, String message, T data) {
        this.code = code;
        this.message = message;
        this.data = data;
    }

    public static <T> R<T> ok(T data) {
        return new R<T>(ErrorCode.OK.getCode(), "ok", data);
    }

    public static <T> R<T> ok() {
        return new R<T>(ErrorCode.OK.getCode(), "ok", null);
    }

    public static <T> R<T> fail(int code, String message) {
        return new R<T>(code, message, null);
    }

    public static <T> R<T> fail(ErrorCode code) {
        return new R<T>(code.getCode(), code.getMsg(), null);
    }

    public int getCode() {
        return code;
    }

    public void setCode(int code) {
        this.code = code;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public T getData() {
        return data;
    }

    public void setData(T data) {
        this.data = data;
    }
}
