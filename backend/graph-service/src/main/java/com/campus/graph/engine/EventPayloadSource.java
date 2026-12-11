package com.campus.graph.engine;

import java.util.Map;
import java.util.Optional;

/**
 * 上游事件体的取数通道（K-02）。
 *
 * <p>为什么必须有这层接口：{@code event_log} 里没有事件体——幂等键是幂等字段的 SHA-256，
 * 原样落库等于把敏感值再抄一份（{@code SceneEventKey} 注释）。所以"重放"要真正执行，
 * 一定得回上游按 {@code event_key} 取原始载荷，这是外部依赖，不是本服务能自己补的。
 *
 * <p>默认实现返回空：没有通道时回放退化为"判定 + 失败清单导出"，如实标注
 * {@code 上游无事件体}，而不是编一份假载荷去写图。接入 Kafka 或上游库时替换这个实现即可，
 * 回放逻辑一行不用改。
 */
public interface EventPayloadSource {

    /**
     * 按幂等键取原始事件载荷。
     *
     * @return 载荷；取不到返回 empty（不要返回空 Map，那会让"没有事件体"与"事件体是空的"混淆）
     */
    Optional<Map<String, Object>> findByEventKey(String eventKey, String eventType);

    /** 默认通道：永远取不到。 */
    static EventPayloadSource empty() {
        return (eventKey, eventType) -> Optional.empty();
    }
}
