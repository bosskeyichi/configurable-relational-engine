package com.campus.graph.service;

import com.campus.graph.dto.SceneModelView;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.SceneModel;
import com.campus.graph.engine.SceneRegistry;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 场景模型快照（第九轮候选10）。
 *
 * <p>三件事定死在这里：
 * <ol>
 *   <li><b>只读</b>：不接受任何写操作，也不做场景切换。切换是 {@code SceneController} 的职责，
 *       混进来会让"看一眼配置"变成"可能改了配置"；</li>
 *   <li><b>降级不失败</b>：配置未加载/加载失败时回落到硬编码基线并标 {@code degraded=true}。
 *       出 500 会让所有消费方跟着不可用，而它们本来可以直接用硬编码顶着；</li>
 *   <li><b>按字段裁剪</b>：{@code fields} 为空返回三段全量，指定了只返回指定的那几段，
 *       减少消费方不需要的传输。</li>
 * </ol>
 */
@Service
public class SceneModelService {

    /** 可选的字段段名。拼错要能被看见，不能静默当成"没指定"。 */
    public static final Set<String> SUPPORTED_FIELDS = Set.of("metrics", "rules", "terminology");

    /**
     * 硬编码基线：配置不可用时的回落内容。
     *
     * <p>这不是"另一份配置"，而是最小可用兜底——术语表只覆盖三个核心实体，
     * metrics/rules 给空列表。给多了就会有人拿它当配置用，
     * 那时降级态和正常态的数据就分不出来了。
     */
    private static final Map<String, String> BASELINE_TERMINOLOGY = Map.of(
            "student", "学生",
            "course", "课程",
            "teacher", "教师");

    private final GraphSceneTypes sceneTypes;

    public SceneModelService(GraphSceneTypes sceneTypes) {
        this.sceneTypes = sceneTypes;
    }

    /**
     * 取场景模型快照。
     *
     * @param fields 需要的段名，逗号分隔；空或 null 表示全量
     * @throws IllegalArgumentException 段名不在 {@link #SUPPORTED_FIELDS} 内
     */
    public SceneModelView snapshot(String fields) {
        return snapshot(fields, null);
    }

    /**
     * 按指定场景取模型快照。
     *
     * @param sceneId 调用方所属场景；null/空表示跟随全局激活场景。
     *                下游（大屏、术语表）用它取自己域的术语与指标定义，
     *                否则员工账号会拿到校园的「院系」「第 1 组」。
     */
    public SceneModelView snapshot(String fields, String sceneId) {
        Set<String> wanted = parseFields(fields);
        SceneRegistry registry = sceneTypes.registryOrNull();
        if (registry == null) {
            return degraded(wanted, "未找到场景配置目录，按枚举基线运行");
        }
        SceneModel model;
        try {
            model = registry.active();
            if (sceneId != null && !sceneId.isBlank() && !sceneId.equals(model.sceneId())) {
                try {
                    SceneModel own = registry.loader().load(registry.tenantId(), sceneId);
                    if (own != null && own.entities() != null && !own.entities().isEmpty()) {
                        model = own;
                    }
                } catch (Exception ignored) {
                    // 指定场景配置不可用时保持全局，至少下游能拿到一份可用口径
                }
            }
        } catch (RuntimeException e) {
            // 场景未初始化也算配置不可用：此时消费方应该走硬编码，而不是拿不到任何东西
            return degraded(wanted, "场景尚未初始化：" + e.getMessage());
        }
        return fromModel(model, wanted);
    }

    private SceneModelView fromModel(SceneModel model, Set<String> wanted) {
        List<SceneModelView.MetricView> metrics = new ArrayList<>();
        if (wanted.contains("metrics")) {
            for (SceneModel.MetricDef m : model.metrics()) {
                metrics.add(new SceneModelView.MetricView(m.key(), m.label(), m.kind(),
                        m.weight(), m.derived(), m.inputs()));
            }
        }
        List<SceneModelView.RuleView> rules = new ArrayList<>();
        if (wanted.contains("rules")) {
            for (SceneModel.RuleDef r : model.rules()) {
                rules.add(new SceneModelView.RuleView(r.key(), r.label(), r.severity()));
            }
        }
        Map<String, String> terminology = new LinkedHashMap<>();
        if (wanted.contains("terminology")) {
            terminology.putAll(model.terminology());
        }
        return new SceneModelView(model.sceneId(), model.name(), model.version(), model.tenantId(),
                SceneModelView.SOURCE_CONFIG, false, null, metrics, rules, terminology);
    }

    private SceneModelView degraded(Set<String> wanted, String reason) {
        List<SceneModelView.MetricView> metrics = new ArrayList<>();
        List<SceneModelView.RuleView> rules = new ArrayList<>();
        Map<String, String> terminology = new LinkedHashMap<>();
        if (wanted.contains("terminology")) {
            terminology.putAll(BASELINE_TERMINOLOGY);
        }
        return new SceneModelView("campus", "campus", "baseline", null,
                SceneModelView.SOURCE_HARDCODED, true, reason, metrics, rules, terminology);
    }

    /**
     * 解析 fields。段名拼错直接拒绝：静默返回空段会让调用方以为"这个场景没有规则"，
     * 那种"少给了但看起来正常"的结果比报错难查得多。
     */
    private static Set<String> parseFields(String fields) {
        if (fields == null || fields.isBlank()) {
            return new LinkedHashSet<>(SUPPORTED_FIELDS);
        }
        Set<String> out = new LinkedHashSet<>();
        for (String raw : fields.split(",")) {
            String f = raw.trim();
            if (f.isEmpty()) {
                continue;
            }
            if (!SUPPORTED_FIELDS.contains(f)) {
                throw new IllegalArgumentException("不支持的字段：" + f + "，可选 " + SUPPORTED_FIELDS);
            }
            out.add(f);
        }
        return out.isEmpty() ? new LinkedHashSet<>(SUPPORTED_FIELDS) : out;
    }
}
