package com.campus.ai.scene;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 场景词汇表：画像指标口径、规则名、术语表（来自 graph-service 的 {@code GET /api/graph/scene/model}）。
 *
 * <h3>为什么由 graph-service 正面输出、本服务不直读 scene.json</h3>
 * graph-service 是 {@code SceneModel} 的唯一持有者。让 ai-service 也读同一份文件，等于两处解析、
 * 两处缓存、两处热切换时机——同一份配置在两个进程里各解析一次，就必然出现"一个已切、另一个还没切"
 * 的窗口，而那时提示词里的术语和判定用的口径是错位的。
 *
 * <h3>为什么带 degraded 而不是抛异常</h3>
 * 配置取不到时本服务仍要能回答：提示词里少一段术语表，比整个 NL2SQL 不可用轻得多。
 * 但<b>降级必须被看见</b>——{@link #degraded()} 与 {@link #degradeReason()} 会进响应体，
 * 让调用方知道这一轮用的不是场景口径。静默用基线，等于把"配置没接上"伪装成"配置就是这样"。
 *
 * <h3>为什么白名单视图不在这里</h3>
 * {@code AiProperties.sqlWhitelistViews} 是 ADR-10 的安全红线，必须留在本地配置。
 * 让它跟着远端配置走，等于把"能查哪些表"的决定权交给了另一个服务的一次配置变更。
 * 本类只承载<b>展示口径</b>（术语、指标名、规则名），不承载任何安全判定。
 */
public record SceneVocabulary(
        String sceneId,
        String name,
        String version,
        boolean degraded,
        String degradeReason,
        Map<String, Metric> metrics,
        Map<String, Rule> rules,
        Map<String, String> terminology) {

    /** 配置来源常量，与 graph-service {@code SceneModelView} 的取值一致。 */
    public static final String SOURCE_CONFIG = "config";
    public static final String SOURCE_HARDCODED = "hardcoded";

    /**
     * 画像指标口径：{@code label} 是展示名，{@code weight} 是场景配置原值（不归一）。
     *
     * <p>{@code weight} 保留原值而不是在这里归一：归一要乘以什么、四舍五入到几位，
     * 属于消费方的展示决定；在这里归一，两边算出的数就会对不上账。
     */
    public record Metric(String key, String label, String kind, double weight, List<String> inputs) {
        public Metric {
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
        }
    }

    /** 规则名：只带展示需要的字段，不含表达式——表达式是判定用的，不是文案。 */
    public record Rule(String key, String label, String severity) {
    }

    public SceneVocabulary {
        metrics = metrics == null ? Map.of() : Map.copyOf(metrics);
        rules = rules == null ? Map.of() : Map.copyOf(rules);
        terminology = terminology == null ? Map.of() : Map.copyOf(terminology);
    }

    /**
     * 硬编码基线：配置不可用时的回落内容。
     *
     * <p>刻意给得很少——只保留三条核心术语。给多了就会有人拿它当配置用，
     * 那时降级态和正常态的数据就分不出来了。
     */
    public static SceneVocabulary baseline(String reason) {
        Map<String, String> term = new LinkedHashMap<>();
        term.put("student", "学生");
        term.put("course", "课程");
        term.put("teacher", "教师");
        return new SceneVocabulary("campus", "campus", "baseline", true, reason,
                Map.of(), Map.of(), term);
    }

    /** 是否拿到了真实配置。 */
    public boolean fromConfig() {
        return !degraded;
    }

    /**
     * 术语表提示词片段。
     *
     * <p>空表返回空串而不是"（无）"这类占位：提示词里多一句无意义的话，
     * 模型就多一个可以发挥的位置，而这段话的唯一作用是给术语，没有术语时它不该存在。
     */
    public String terminologyHint() {
        if (terminology.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("场景术语（问句里的这些词按此理解）：\n");
        terminology.forEach((k, v) -> sb.append("- ").append(k).append(" = ").append(v).append('\n'));
        return sb.toString();
    }

    /** 规则名提示词片段。规则名是业务口径，写死在提示词里改一次要发版。 */
    public String ruleHint() {
        if (rules.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("可用预警规则（只用于解释，不要生成对这些规则的查询）：\n");
        rules.values().forEach(r -> sb.append("- ").append(r.key()).append('（')
                .append(r.label()).append("，").append(r.severity()).append("）\n"));
        return sb.toString();
    }

    /** 画像指标口径提示词片段：只给名称与权重，不给表达式（表达式是判定用的，不是文案）。 */
    public String metricHint() {
        if (metrics.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("画像指标口径（权重为场景配置原值）：\n");
        metrics.values().forEach(m -> sb.append("- ").append(m.key()).append('（')
                .append(m.label()).append("，权重 ").append(m.weight()).append("）\n"));
        return sb.toString();
    }

    /** 降级说明：只在降级时非空，进提示词与响应体，让"用的不是场景口径"这件事可见。 */
    public String degradedNote() {
        return degraded
                ? "注意：场景配置当前不可用（" + degradeReason() + "），以下术语为内置基线，可能与当前场景不一致。\n"
                : "";
    }
}
