package com.campus.graph.engine;

import java.time.Instant;
import java.util.Map;

/**
 * 回放后的轨迹重算触发（{@code recomputeAfter} 的落点）。
 *
 * <h3>为什么是接口而不是直接调 realtime-service</h3>
 * 重算能力属 realtime-service（{@code POST /api/realtime/trajectory/rerun}），
 * 而本服务当前没有 HTTP 客户端依赖，也没有该接口的内部令牌配置。直接写死一个地址，
 * 部署形态一变（容器内服务名 vs 本机 localhost）就断，且断在运行时而不是启动时。
 *
 * <p>做成接口后：未配置时 {@link #unavailable()} 如实返回「未接入」，
 * 配好之后再换一个实现，回放主流程一行不用改。
 */
public interface ReplayRecomputeTrigger {

    /** 是否已接入重算能力。false 时回放结果里如实标 {@code unavailable}。 */
    boolean available();

    /**
     * 触发一次重算。
     *
     * @return 重算统计（如 scanned/created），会原样并入回放出参
     */
    Map<String, Object> recompute(String sceneId, Instant from, Instant to);

    /** 未接入时的空实现：available() 恒 false，recompute 抛异常防止被误调。 */
    static ReplayRecomputeTrigger unavailable() {
        return new ReplayRecomputeTrigger() {
            @Override
            public boolean available() {
                return false;
            }

            @Override
            public Map<String, Object> recompute(String sceneId, Instant from, Instant to) {
                throw new UnsupportedOperationException("未接入轨迹重算能力");
            }
        };
    }
}
