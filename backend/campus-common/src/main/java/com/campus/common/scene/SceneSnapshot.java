package com.campus.common.scene;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 场景配置快照（{@code GET /api/graph/scene/model} 的消费侧形态）。
 *
 * <p>为什么由 graph-service 正面输出、各服务不直读 scene.json：graph-service 是
 * {@code SceneModel} 的唯一持有者。让九个服务各自解析同一份文件，等于九处缓存、
 * 九次热切换时机——同一份配置在多个进程里各解析一次，就必然出现「一个已切、另一个还没切」
 * 的窗口，那时提示词里的术语和判定口径是错位的。
 *
 * <p>为什么带 {@code degraded}/{@code stale} 两个独立标记：
 * <ul>
 *   <li>{@code degraded} —— 这份内容<b>不是</b>当前场景配置（基线兜底，或上游自己降级）；</li>
 *   <li>{@code stale} —— 这份内容<b>曾经是</b>真实配置，但最近一次刷新失败了，用的是旧值。</li>
 * </ul>
 * 两者都要求调用方把「口径可能不准」暴露出去，但处置不同：degraded 说明没接上，
 * stale 说明接上过但断了。合并成一个布尔值，排障时分不清是配错了还是图服务挂了。
 */
public record SceneSnapshot(
        String sceneId,
        String name,
        String version,
        String tenantId,
        boolean degraded,
        boolean stale,
        String degradeReason,
        Map<String, Metric> metrics,
        Map<String, Rule> rules,
        Map<String, String> terminology,
        long fetchedAt) {

    /** 配置来源常量，与 graph-service {@code SceneModelView} 的取值一致。 */
    public static final String SOURCE_CONFIG = "config";
    public static final String SOURCE_HARDCODED = "hardcoded";

    /**
     * 画像指标口径。{@code weight} 保留场景配置原值，不在这里归一——
     * 归一要乘以什么、四舍五入到几位属于消费方的展示决定，这里归一两边就对不上账。
     */
    public record Metric(String key, String label, String kind, double weight, List<String> inputs) {
        public Metric {
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
        }
    }

    /** 规则名：只带展示需要的字段，不含表达式——表达式是判定用的，不是文案。 */
    public record Rule(String key, String label, String severity) {
    }

    public SceneSnapshot {
        metrics = metrics == null ? Map.of() : Map.copyOf(metrics);
        rules = rules == null ? Map.of() : Map.copyOf(rules);
        terminology = terminology == null ? Map.of() : Map.copyOf(terminology);
    }

    /**
     * 基线快照：从未成功取到过配置时的兜底。
     *
     * <p>刻意给得很少——术语只覆盖三个核心实体，metrics/rules 为空。
     * 给多了就会有人拿它当配置用，那时降级态与正常态的数据就分不出来了。
     */
    public static SceneSnapshot baseline(String reason) {
        Map<String, String> term = new LinkedHashMap<>();
        term.put("student", "学生");
        term.put("course", "课程");
        term.put("teacher", "教师");
        return new SceneSnapshot("campus", "campus", "baseline", null,
                true, false, reason, Map.of(), Map.of(), term, 0L);
    }

    /**
     * 把一份真实快照标记为「刷新失败、沿用旧值」。
     *
     * <p>内容原样保留：刷新失败时最该保住的正是上一次的口径，换成基线等于把
     * 「图服务暂时连不上」放大成「所有术语都退回三个词」。
     */
    public SceneSnapshot asStale(String reason) {
        return new SceneSnapshot(sceneId, name, version, tenantId, true, true, reason,
                metrics, rules, terminology, fetchedAt);
    }

    public boolean fromConfig() {
        return !degraded;
    }

    /** 术语查表；缺失时返回原 key 而不是抛异常（术语表本来就允许不全）。 */
    public String term(String key) {
        return terminology.getOrDefault(key, key);
    }

    /** 指标展示名；缺失时返回原 key。 */
    public String metricLabel(String key) {
        Metric m = metrics.get(key);
        return m == null ? key : m.label();
    }

    /** 规则展示名；缺失时返回原 key。 */
    public String ruleLabel(String key) {
        Rule r = rules.get(key);
        return r == null ? key : r.label();
    }
}
