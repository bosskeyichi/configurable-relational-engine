package com.campus.graph.engine;

import com.campus.graph.engine.SceneModel.MetricDef;
import com.campus.graph.engine.SceneModel.RuleDef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按场景配置计算画像指标与预警规则。
 *
 * <p>算法本身不在这里实现：本科类只按配置里的 expression 求值，并处理
 * "加权合成"与"派生指标"两种口径。新增指标改配置即可，新增算法才需要改代码。
 *
 * <p>权重口径（P2 确认②）：weight 之和为 1 的指标参与加权合成；派生指标
 * （kind=expression，由其它指标算出）不写 weight，否则同一次合成会重复计入。
 */
public class SceneCalculator {

    private final SceneModel scene;
    private final Map<String, SceneExpression> metricExpr = new LinkedHashMap<>();
    private final Map<String, SceneExpression> ruleExpr = new LinkedHashMap<>();

    public SceneCalculator(SceneModel scene) {
        this.scene = scene;
        for (MetricDef m : scene.metrics()) {
            metricExpr.put(m.key(), SceneExpression.compile(m.expression()));
        }
        for (RuleDef r : scene.rules()) {
            ruleExpr.put(r.key(), SceneExpression.compile(r.expression()));
        }
    }

    public SceneModel scene() {
        return scene;
    }

    /**
     * 计算全部指标。inputs 是属性值（如 gpa、credit）；指标之间允许引用，
     * 按声明顺序求值，不做拓扑排序——声明顺序就是依赖顺序，写反了加载期会因
     * 取不到值直接报错，不会静默算错。
     */
    public Map<String, Double> computeMetrics(Map<String, Double> inputs) {
        Map<String, Double> values = new LinkedHashMap<>(inputs);
        for (MetricDef m : scene.metrics()) {
            SceneExpression expr = metricExpr.get(m.key());
            double v = expr.evaluate(values::get);
            values.put(m.key(), v);
        }
        return values;
    }

    /**
     * 只算指定评分组的指标。
     *
     * <p>为什么需要它：场景可以叠加多个能力包，每个包带自己的一套评分指标。
     * 全部一起算时，只要有一组的输入没喂（校园画像不该被要求提供 costSeconds），
     * 整个计算就抛「变量无值」——调用方只是想算画像分，却被跑腿的指标拦住。
     *
     * <p>这不是「容错跳过」：缺输入是有意义的信号，该报错就报错。
     * 区别在于<b>范围</b>——不属于本次计算范围的组，本来就不该参与求值。
     *
     * @param group 评分组名（指标定义里的 group，缺省是本场景 id）；null 表示全部
     */
    public Map<String, Double> computeMetrics(Map<String, Double> inputs, String group) {
        if (group == null) {
            return computeMetrics(inputs);
        }
        Map<String, Double> values = new LinkedHashMap<>(inputs);
        for (MetricDef m : scene.metrics()) {
            if (!group.equals(m.groupOr(scene.sceneId()))) {
                continue;
            }
            SceneExpression expr = metricExpr.get(m.key());
            double v = expr.evaluate(values::get);
            values.put(m.key(), v);
        }
        return values;
    }

    /** 本场景出现的所有评分组，按声明顺序。 */
    public List<String> metricGroups() {
        java.util.LinkedHashSet<String> groups = new java.util.LinkedHashSet<>();
        scene.metrics().forEach(m -> groups.add(m.groupOr(scene.sceneId())));
        return List.copyOf(groups);
    }

    /** 综合分：weight>0 的指标按权重相加。没有带权重的指标时返回 null，不返回 0 冒充。 */
    public Double compositeScore(Map<String, Double> metricValues) {
        double sum = 0d;
        boolean any = false;
        for (MetricDef m : scene.metrics()) {
            if (m.weight() > 0) {
                Double v = metricValues.get(m.key());
                if (v == null) {
                    return null;
                }
                sum += v * m.weight();
                any = true;
            }
        }
        return any ? sum : null;
    }

    /** 命中的规则 key。表达式取不到值时跳过该规则而不是当 0 处理，避免把"无数据"误判为"异常"。 */
    public List<String> hitRules(Map<String, Double> values) {
        List<String> hits = new ArrayList<>();
        for (RuleDef r : scene.rules()) {
            try {
                if (ruleExpr.get(r.key()).test(values::get)) {
                    hits.add(r.key());
                }
            } catch (SceneConfigException e) {
                // 规则输入缺失：数据不足，不下结论
            }
        }
        return hits;
    }
}
