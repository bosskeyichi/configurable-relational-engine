package com.campus.graph.dto;

import java.util.List;
import java.util.Map;

/**
 * 场景模型快照（第九轮候选10：{@code GET /api/graph/scene/model} 的出参）。
 *
 * <p>为什么由 graph-service 正面输出、不让 ai-service 直读 scene.json：
 * graph-service 是 {@code SceneModel} 的唯一持有者（{@code SceneRegistry}）。
 * 让另一个进程也读同一份文件，等于两处解析、两处缓存、两处热切换时机——
 * 同一份配置在一个进程里解析两次，就一定会出现"一个进程已切、另一个还没切"的窗口。
 *
 * <p><b>兜底纪律</b>：配置不可用时回落硬编码并标 {@code degraded=true}，
 * 而不是返回 500。九服务里任何一个没接通都不该让整个服务不可用——
 * 配置化的目的是减少硬编码，不是把可用性做低。
 */
public record SceneModelView(
        String sceneId,
        String name,
        String version,
        String tenantId,
        String configSource,
        boolean degraded,
        String degradeReason,
        List<MetricView> metrics,
        List<RuleView> rules,
        Map<String, String> terminology) {

    /** 配置来源常量。出参里直接给字符串，前端与其它服务按值判断，不解析枚举名。 */
    public static final String SOURCE_CONFIG = "config";
    public static final String SOURCE_HARDCODED = "hardcoded";

    /**
     * 画像权重项。{@code weight} 是场景配置 {@code metrics[].weight} 的原值，
     * 不做归一——归一在消费方算，这里改了会让两边对不上账。
     */
    public record MetricView(String key, String label, String kind,
                             double weight, boolean derived, List<String> inputs) {
    }

    /** 规则名项。只带展示需要的字段，不含表达式——表达式是判定用的，不是文案。 */
    public record RuleView(String key, String label, String severity) {
    }
}
