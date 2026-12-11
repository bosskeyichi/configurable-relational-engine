package com.campus.realtime.common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一响应体（docs/API契约.md §0.2）。
 *
 * <pre>
 * { "code": 0, "message": "success", "data": {}, "traceId": "7f3c1a9e2b8d4c60", "timestamp": 1795438800000 }
 * </pre>
 */
public class ApiResponse<T> {

    private int code;
    private String message;
    private T data;
    private String traceId;
    private long timestamp;

    public ApiResponse() {
    }

    public ApiResponse(int code, String message, T data, String traceId) {
        this.code = code;
        this.message = message;
        this.data = data;
        this.traceId = traceId;
        this.timestamp = System.currentTimeMillis();
    }

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "success", data, com.campus.realtime.common.TraceContext.current());
    }

    public static <T> ApiResponse<T> fail(ErrorCode ec) {
        return new ApiResponse<>(ec.getCode(), ec.getMessage(), null, TraceContext.current());
    }

    public static <T> ApiResponse<T> fail(int code, String message) {
        return new ApiResponse<>(code, message, null, TraceContext.current());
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

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    /** 带 dataAsOf 的响应体（API 契约 §5.5/§5.6 要求：实时数据必须标注数据截止时间）。 */
    public static Map<String, Object> body(int code, String message, Object data, String dataAsOf, String traceId) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        m.put("data", data);
        m.put("dataAsOf", dataAsOf);
        m.put("traceId", traceId);
        m.put("timestamp", System.currentTimeMillis());
        return m;
    }
}

