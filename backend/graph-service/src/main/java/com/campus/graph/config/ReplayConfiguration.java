package com.campus.graph.config;

import com.campus.graph.engine.EventPayloadSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 回放依赖的上游事件体通道装配。
 *
 * <p>默认给空实现：本服务没有"按 event_key 取原始载荷"的能力，event_log 里也没有事件体
 * （幂等键是哈希，见 SceneEventKey 注释）。回放因此退化为"判定 + 失败清单导出"，
 * apply 时如实标 {@code 上游无事件体}，不编假载荷去写图。
 *
 * <p>接上游（Kafka 保留期内按 key 回查、或上游库按主键查）时在这里换一个实现即可，
 * 回放判定逻辑一行不用改。
 */
@Configuration
public class ReplayConfiguration {

    @Bean
    public EventPayloadSource eventPayloadSource() {
        return EventPayloadSource.empty();
    }

    /**
     * 回放后的轨迹重算触发。
     *
     * <p>默认给「未接入」实现：重算能力在 realtime-service
     * （{@code POST /api/realtime/trajectory/rerun}），本服务当前没有该接口的地址与内部令牌配置。
     * 写死一个地址会让部署形态一变（容器内服务名 vs 本机）就断在运行时而不是启动时。
     *
     * <p>未接入时回放结果里如实标 {@code recompute.status=unavailable} 并给出原因，
     * 不假装重算过——假装会让运维以为告警已更新，实际还是旧结果。
     *
     * <p>为什么必须有一个 Bean：{@code ReplayLinkageService} 强依赖它。没有默认实现时
     * 整个 Spring 上下文起不来，那会让「回放三参数」这个可选功能把服务的其它部分一起拖垮。
     */
    @Bean
    public com.campus.graph.engine.ReplayRecomputeTrigger replayRecomputeTrigger() {
        return com.campus.graph.engine.ReplayRecomputeTrigger.unavailable();
    }
}
