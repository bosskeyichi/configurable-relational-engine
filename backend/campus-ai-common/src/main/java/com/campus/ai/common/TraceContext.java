package com.campus.ai.common;

/** 链路追踪上下文（网关注入 X-Trace-Id，缺失时生成）。 */
public final class TraceContext {

    private static final ThreadLocal<String> HOLDER = new ThreadLocal<>();

    private TraceContext() {
    }

    public static void set(String traceId) {
        HOLDER.set(traceId);
    }

    public static String current() {
        String v = HOLDER.get();
        return v == null ? "unknown" : v;
    }

    public static void clear() {
        HOLDER.remove();
    }

    public static String generate() {
        return Long.toHexString(System.nanoTime()) + Long.toHexString(System.currentTimeMillis()).substring(4);
    }
}
