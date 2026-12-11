package com.campus.graph.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一条事件的指标观测缓冲。
 *
 * <p>为什么不逐条直接写属性：指标观测是事件的一部分，要跟事件一起提交。
 * 逐条写会在事务中途产生可观测的中间值，而"平均分被算到一半"这种状态
 * 会让前端刚好在那一刻取数的用户看到错的分。
 *
 * <p>flush 默认只清空；接入画像计算后由 sink 落属性或投给算法。
 */
public class SceneMetricBuffer {

    /** 一条观测。observedAt 为业务时间字符串，保留原样不做时区换算。 */
    public record Observation(String metric, String entity, String instance,
                              double value, String observedAt) {
    }

    private final List<Observation> pending = new ArrayList<>();
    private int flushed;

    public void observe(String metric, String entity, String instance, double value, String observedAt) {
        pending.add(new Observation(metric, entity, instance, value, observedAt));
    }

    public List<Observation> pending() {
        return Collections.unmodifiableList(pending);
    }

    /** 本次事件观测条数，供结果返回。 */
    public int drainCount() {
        int n = pending.size();
        pending.clear();
        return n;
    }

    /** 丢弃缓冲：事件失败时不该把没提交的观测算进统计。 */
    public void clear() {
        pending.clear();
    }

    /** 提交。默认实现把观测转成快照供调用方读取，不做持久化。 */
    public void flush() {
        if (pending.isEmpty()) {
            return;
        }
        flushed += pending.size();
        List<Observation> snapshot = new ArrayList<>(pending);
        pending.clear();
        for (Observation o : snapshot) {
            onCommitted(o);
        }
    }

    /** 单条观测提交后的回调。默认空实现，接入画像计算时覆盖。 */
    protected void onCommitted(Observation observation) {
    }

    /** 累计已提交观测数，供诊断。 */
    public int totalFlushed() {
        return flushed;
    }

    /** 按指标名分组，供断言与审计。 */
    public Map<String, Double> sumByMetric(List<Observation> observations) {
        Map<String, Double> out = new LinkedHashMap<>();
        for (Observation o : observations) {
            out.merge(o.metric(), o.value(), Double::sum);
        }
        return out;
    }
}
