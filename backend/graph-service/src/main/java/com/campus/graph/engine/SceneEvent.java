package com.campus.graph.engine;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;

/**
 * 一条待执行的事件。
 *
 * <p>信封字段与 payload 分开：payload 里可能有同名字段（比如业务自己的 sceneId），
 * 混在一起会被遮蔽，出问题时说不清读到的是哪个。
 *
 * @param tenantId  租户，配置目录层级用
 * @param sceneId   场景 id，幂等键参与构成
 * @param eventType 配置里 eventTypes[].key
 * @param occurredAt 业务发生时间，已由 timeField 求值得出
 * @param payload   原始事件体，effects 的 $.path 从这里取值
 * @param traceId   链路追踪 id，落审计
 */
public record SceneEvent(String tenantId, String sceneId, String eventType,
                         Instant occurredAt, JsonNode payload, String traceId) {

    public SceneEvent {
        if (eventType == null || eventType.isBlank()) {
            throw new SceneConfigException("事件类型不能为空");
        }
    }

    public static SceneEvent of(String sceneId, String eventType, Instant occurredAt, JsonNode payload) {
        return new SceneEvent("default", sceneId, eventType, occurredAt, payload, null);
    }
}
