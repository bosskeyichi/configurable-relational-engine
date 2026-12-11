package com.campus.ai.common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一响应体（docs/API契约.md §0.2），并提供带 {@code dataAsOf} 的变体
 * （ADR-09：AI 输出必须标注数据截止时间，区分 T+1 与实时）。
 */
public final class ApiResponse {

    private ApiResponse() {
    }

    public static <T> Map<String, Object> ok(T data) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", 0);
        m.put("message", "success");
        m.put("data", data);
        m.put("traceId", TraceContext.current());
        m.put("timestamp", System.currentTimeMillis());
        return m;
    }

    public static <T> Map<String, Object> okDataAsOf(T data, String dataAsOf) {
        Map<String, Object> m = ok(data);
        m.put("dataAsOf", dataAsOf);
        return m;
    }

    public static Map<String, Object> fail(int code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        m.put("data", null);
        m.put("traceId", TraceContext.current());
        m.put("timestamp", System.currentTimeMillis());
        return m;
    }
}
