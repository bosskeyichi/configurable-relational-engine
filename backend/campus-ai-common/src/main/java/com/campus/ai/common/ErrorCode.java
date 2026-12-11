package com.campus.ai.common;

/**
 * 错误码（严格取自 docs/API契约.md §0.5，AI 段 60001–60004 为项目负责人确认 Q-K2/ADR-03 固定值）。
 */
public enum ErrorCode {

    PARAM_INVALID(10001, "参数校验失败"),
    STUDENT_NOT_FOUND(40002, "学生不存在"),
    SCOPE_FORBIDDEN(30002, "数据范围越权"),
    ROLE_FORBIDDEN(30001, "角色无权访问"),
    /** Ollama 未启动 / 并发闸门满 / 排队超限（ADR-03）。 */
    AI_MODEL_UNAVAILABLE(60001, "AI 模型不可用"),
    /** NL2SQL 生成的 SQL 未通过四层校验（ADR-10 / 项目负责人确认 Q-K2）。 */
    SQL_REJECTED(60002, "生成的 SQL 未通过安全校验"),
    /** 推理超时（30s 且降级模型亦失败）或 SQL 执行超时（L4 10s）。 */
    AI_TIMEOUT(60003, "推理超时"),
    /** 画像数据未就绪（Spark 批处理未产出，ADR-09 T+1）。 */
    PORTRAIT_NOT_READY(60004, "画像数据未就绪"),
    INTERNAL(99999, "服务器内部错误");

    private final int code;
    private final String message;

    ErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }
}
