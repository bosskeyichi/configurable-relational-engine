package com.campus.ai.evidence;

import java.time.Instant;
import java.util.Map;

/**
 * 一条证据（项目负责人确认 G-02：答案后强制展示证据原文）。
 *
 * <p>{@code refId} 由系统编号、不由模型生成：模型只负责在答案里引用 {@code [E3]}，
 * 编号错了是渲染问题不是事实问题。编号稳定才谈得上"可核对"。
 *
 * <p>{@code payloadRef} 是证据原文的稳定句柄。为什么不让前端从 refId 推：
 * refId 是一次问答内的序号，换个问题就从 E1 重新开始，拿它做取原文的键必然错位。
 */
public record EvidenceUnit(
        String refId,
        Kind kind,
        Instant at,
        Window window,
        Subject subject,
        String summary,
        String source,
        String timeField,
        String payloadRef,
        boolean openable,
        boolean truncated,
        Map<String, Object> payload) {

    /** 证据类型。三类数据的时间语义不同，靠 kind 区分而不是合并成一个时间字段。 */
    public enum Kind {
        SNAPSHOT,
        EVENT,
        ALERT
    }

    /** 时间窗。{@code from} 与 {@code to} 都是闭区间端点。 */
    public record Window(Instant from, Instant to) {
    }

    /** 主体。图上的业务 id，不含身份明文。 */
    public record Subject(String type, String id) {
    }

    public EvidenceUnit {
        if (refId == null || refId.isBlank()) {
            throw new IllegalArgumentException("refId 不能为空：系统编号是引用可核对的前提");
        }
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("source 必填：没有来源的证据不许进证据包");
        }
        if (openable && (payloadRef == null || payloadRef.isBlank())) {
            throw new IllegalArgumentException("openable=true 必须给 payloadRef，否则前端点了取不到原文");
        }
    }
}
