package com.campus.notify.common;

import java.io.Serializable;

/** 统一响应体 {code,msg,data}，与 docs/API契约.md §0.2 一致。 */
public class R<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    private int code;
    private String msg;
    private T data;

    public R() {
    }

    public R(int code, String msg, T data) {
        this.code = code;
        this.msg = msg;
        this.data = data;
    }

    public static <T> R<T> ok(T data) {
        return new R<T>(ErrorCode.OK.getCode(), "ok", data);
    }

    public static <T> R<T> ok() {
        return new R<T>(ErrorCode.OK.getCode(), "ok", null);
    }

    public static <T> R<T> fail(ErrorCode code) {
        return new R<T>(code.getCode(), code.getMsg(), null);
    }

    public static <T> R<T> fail(int code, String msg) {
        return new R<T>(code, msg, null);
    }

    public int getCode() {
        return code;
    }

    public void setCode(int code) {
        this.code = code;
    }

    public String getMsg() {
        return msg;
    }

    public void setMsg(String msg) {
        this.msg = msg;
    }

    public T getData() {
        return data;
    }

    public void setData(T data) {
        this.data = data;
    }
}
