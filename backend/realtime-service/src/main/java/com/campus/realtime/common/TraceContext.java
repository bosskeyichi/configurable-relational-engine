package com.campus.realtime.common;

/**
 * 链路追踪上下文（网关注入 X-Trace-Id，服务缺失时自行生成，API契约 §0.4）。
 */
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

    /** 生成 16 位十六进制 traceId（与 SkyWalking traceId 形态一致）。 */
    public static String generate() {
        return Long.toHexString(System.nanoTime()) + Long.toHexString(System.currentTimeMillis()).substring(4);
    }
}
