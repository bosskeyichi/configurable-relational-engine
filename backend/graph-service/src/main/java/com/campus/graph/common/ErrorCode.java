package com.campus.graph.common;

/**
 * 错误码。仅声明 graph-service 会返回的码，来源 docs/API契约.md（§4 图服务 + 全局错误码表）。
 */
public enum ErrorCode {

    /** 成功 */
    OK(0, "ok"),

    /** 参数校验失败（全局） */
    PARAM_INVALID(40001, "参数不合法"),

    /** 学生不存在 / 目标节点不存在（全局 40002） */
    TARGET_NOT_FOUND(40002, "目标不存在"),

    /** 图查询深度超限（API §4.1：depth&gt;2 拒绝，防图爆炸） */
    DEPTH_EXCEEDED(10001, "图查询深度超限，最大 2 跳"),

    /** 数据范围越权（API §0.4 L3） */
    NO_PERMISSION(30002, "无数据范围权限"),

    /** 跨租户写入：目标 id 不属于当前租户 */
    CROSS_TENANT_WRITE(40004, "跨租户写入被拒绝"),

    /** 租户 id 非法（不满足字符集或超长） */
    TENANT_INVALID(40005, "租户标识非法"),

    /**
     * 租户配额超限：场景数 / 图节点数 / 事件速率。消息里带维度与当前/上限值。
     *
     * <p>用 42901 而不是原来的 40003：40003 在全局错误码表里是"课程不存在"，
     * 两个语义共用同一个码时，前端按码分流永远只能选边站——要么把配额当成课程缺失，
     * 要么反过来。42901 落在 429 段（配额/频率类），与其他服务的 429 语义同族。
     */
    TENANT_QUOTA_EXCEEDED(42901, "租户配额超限"),

    /**
     * 租户不在准入名单，或该场景已被熔断。
     *
     * <p>与 {@link #TENANT_INVALID} 分开：40005 是"这个 id 根本不合规"（字符集、长度），
     * 这里用的是 {@link #TENANT_INVALID} 的同码不同因——设计 §3.2 要求名单外租户一律
     * {@code 40005 TENANT_NOT_ALLOWED}，所以码复用 40005，但枚举单列一条便于日志与消息区分。
     */
    TENANT_NOT_ALLOWED(40005, "租户不在准入名单或场景已熔断"),

    /** 内部接口令牌缺失或错误 */
    INTERNAL_TOKEN_INVALID(30003, "内部接口令牌无效"),

    /** 角色无权访问（与全局错误码表 30001 对齐） */
    ROLE_FORBIDDEN(30001, "角色无权访问"),

    /** 图数据尚未就绪（未跑过算法 / Neo4j 为空） */
    GRAPH_NOT_READY(60004, "图数据未就绪，请先执行全量图同步与算法计算"),

    /** Neo4j 不可用 */
    NEO4J_UNAVAILABLE(60005, "图数据库不可用"),

    /** 内部错误 */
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
