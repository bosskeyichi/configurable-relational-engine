package com.campus.analytics.common;

/**
 * 链路追踪占位。网关向下游注入 X-Trace-Id（§0.4），此处透传；
 * 未注入时生成 16 位短 ID，便于日志与响应体对齐。
 */
public final class TraceContext {

    private static final ThreadLocal<String> TRACE = new ThreadLocal<>();

    private TraceContext() {
    }

    public static void set(String traceId) {
        TRACE.set(traceId);
    }

    public static String current() {
        String v = TRACE.get();
        if (v != null && !v.isEmpty()) {
            return v;
        }
        return Long.toHexString(System.nanoTime());
    }

    public static void clear() {
        TRACE.remove();
    }
}
