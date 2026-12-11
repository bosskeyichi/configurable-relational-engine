package com.campus.graph.engine;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 隐私预算记账（差分隐私的串行组合规则）。
 *
 * <h3>为什么必须记账</h3>
 * 差分隐私的保证是「一次查询」的。同一个统计反复查 N 次，攻击者取平均就能把噪声压掉
 * N 倍——单次 epsilon=1 查 100 次，等效于 epsilon=100，噪声几乎消失。
 * 这不是理论问题：大屏轮询、页面刷新、脚本抓取都在做同一件事。
 *
 * <h3>串行组合规则（sequential composition）</h3>
 * 对同一个数据集上的 k 次 epsilon_i-差分隐私查询，整体满足
 * {@code epsilon_total = sum(epsilon_i)}-差分隐私。本类按此累计。
 *
 * <p>注意这里用的是<b>最保守</b>的上界：并行组合（各查询作用在不相交的数据子集上）
 * 可以只取最大值，但要证明子集不相交需要知道查询的具体形状，本类做不到，
 * 所以一律按串行累加。宁可高估消耗、提前拒绝，也不要给一个偏乐观的保证。
 *
 * <h3>耗尽后的行为</h3>
 * 预算耗尽时<b>拒绝加噪并如实标记</b>，而不是「继续加噪但不再保证」。
 * 后者等于告诉调用方"这个数字是差分隐私的"，而实际已经不是——比不给数字更糟。
 *
 * <p>按 key 分段记账：不同统计项（overview / warningStats / deptDistribution）
 * 是不同数据集上的查询，各自一份预算。共用一个预算会让查一次大屏就把画像接口的额度吃光。
 */
public final class PrivacyBudget {

    /** 单次查询消耗的预算。1.0 是常见默认值：一次查询把整份预算用完。 */
    public static final double DEFAULT_QUERY_COST = 1.0d;

    /** 总预算上限。达到后拒绝继续加噪。 */
    public static final double DEFAULT_TOTAL = 10.0d;

    private final double total;
    private final Map<String, AtomicReference<Double>> spent = new ConcurrentHashMap<>();

    public PrivacyBudget(double total) {
        if (!(total > 0d) || Double.isInfinite(total)) {
            throw new IllegalArgumentException("隐私总预算必须是大于 0 的有限数，当前 " + total);
        }
        this.total = total;
    }

    /**
     * 一次预算申请的结果。
     *
     * @param granted  是否批准（false 时调用方<b>不得</b>加噪输出，应改为拒绝或输出原始聚合前的空值）
     * @param spent    本次之前已消耗
     * @param cost     本次申请的额度
     * @param remaining 批准后剩余；拒绝时是当前剩余
     * @param reason   拒绝原因，批准时为 null
     */
    public record Grant(boolean granted, double spent, double cost, double remaining, String reason) {
    }

    /**
     * 申请额度。线程安全：同一 key 的并发申请串行判定，不会两个请求同时通过最后一份额度。
     *
     * @param key  统计项标识（如 {@code overview}）
     * @param cost 本次消耗，必须 > 0
     */
    public Grant tryConsume(String key, double cost) {
        if (!(cost > 0d) || Double.isInfinite(cost)) {
            throw new IllegalArgumentException("单次预算消耗必须是大于 0 的有限数，当前 " + cost);
        }
        String k = key == null || key.isBlank() ? "default" : key.trim();
        AtomicReference<Double> slot = spent.computeIfAbsent(k, x -> new AtomicReference<>(0d));
        // 用 synchronized 而不是 CAS 循环：判定与累加必须是一个原子动作，
        // 拆成"先读再写"会让两个请求同时看到同一份剩余额度、同时通过
        synchronized (slot) {
            double used = slot.get();
            double remaining = total - used;
            if (cost > remaining + 1e-9) {
                return new Grant(false, used, cost, Math.max(0d, remaining),
                        "隐私预算已耗尽：已用 " + round(used) + " / 上限 " + round(total)
                                + "，本次需要 " + round(cost));
            }
            double after = used + cost;
            slot.set(after);
            return new Grant(true, used, cost, Math.max(0d, total - after), null);
        }
    }

    /** 按默认消耗申请。 */
    public Grant tryConsume(String key) {
        return tryConsume(key, DEFAULT_QUERY_COST);
    }

    /** 某统计项已消耗的额度。 */
    public double spent(String key) {
        AtomicReference<Double> slot = spent.get(key == null ? "default" : key.trim());
        return slot == null ? 0d : slot.get();
    }

    public double total() {
        return total;
    }

    /** 预算账本快照，供运维接口展示「每个统计项还能查几次」。 */
    public Map<String, Object> describe() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalBudget", round(total));
        Map<String, Object> perKey = new LinkedHashMap<>();
        spent.forEach((k, v) -> perKey.put(k, round(v.get())));
        out.put("spentByKey", perKey);
        return out;
    }

    /** 重置，供测试与「新一轮统计周期开始」。 */
    public void reset() {
        spent.clear();
    }

    private static double round(double v) {
        return Math.round(v * 10000d) / 10000d;
    }
}
