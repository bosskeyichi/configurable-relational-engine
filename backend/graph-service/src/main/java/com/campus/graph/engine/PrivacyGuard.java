package com.campus.graph.engine;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * 统计输出的可控扰动（Laplace 机制）。
 *
 * <p>为什么用 Laplace 而不是加固定幅度：固定幅度对同一条统计反复查询可以取平均反推真值，
 * 噪声必须随查询不同而不同才有意义。Laplace 的尺度 b = sensitivity / epsilon，
 * epsilon 越小噪声越大，这是配置里唯一需要调的旋钮。
 *
 * <p>为什么噪声种子可指定：演示与测试需要可复现。生产环境留空由调用方传固定值即可，
 * 真正的不可复现要求（防止差分攻击）不靠随机种子保证，而靠 epsilon 足够小。
 *
 * <p>边界：本类只做单次查询扰动，不做隐私预算记账，也不做 k-匿名。
 * 连续多次查询的累积泄漏必须在调用侧限制频率，否则再小的 epsilon 也会被平均掉。
 */
public final class PrivacyGuard {

    /** 关闭态：所有方法原样返回。默认就是这个实例，保证改造前输出一字不变。 */
    public static final PrivacyGuard DISABLED = new PrivacyGuard(false, 1.0d, 1.0d, 0L);

    private final boolean enabled;
    private final double epsilon;
    private final double sensitivity;
    private final long seed;

    private PrivacyGuard(boolean enabled, double epsilon, double sensitivity, long seed) {
        if (!(epsilon > 0d) || Double.isInfinite(epsilon)) {
            throw new IllegalArgumentException("epsilon 必须是大于 0 的有限数，当前 " + epsilon);
        }
        if (!(sensitivity > 0d) || Double.isInfinite(sensitivity)) {
            throw new IllegalArgumentException("sensitivity 必须是大于 0 的有限数，当前 " + sensitivity);
        }
        this.enabled = enabled;
        this.epsilon = epsilon;
        this.sensitivity = sensitivity;
        this.seed = seed;
    }

    /**
     * 构造扰动器。enabled 为 false 时仍校验参数：配置写错要在加载期暴露，
     * 而不是等到打开开关那天才发现 epsilon 是 0。
     */
    public static PrivacyGuard of(boolean enabled, double epsilon, double sensitivity, long seed) {
        if (!enabled) {
            // 关闭态不复用 DISABLED，保留 epsilon 供 /current 展示"配置了但未启用"
            return new PrivacyGuard(false, epsilon, sensitivity, seed);
        }
        return new PrivacyGuard(true, epsilon, sensitivity, seed);
    }

    public static PrivacyGuard enabled(double epsilon, double sensitivity, long seed) {
        return of(true, epsilon, sensitivity, seed);
    }

    public boolean enabled() {
        return enabled;
    }

    public double epsilon() {
        return epsilon;
    }

    public double sensitivity() {
        return sensitivity;
    }

    /** 噪声尺度。sensitivity 是"换一条记录最多改变多少统计量"，计数类固定为 1。 */
    public double scale() {
        return sensitivity / epsilon;
    }

    /** 实数加噪。关闭时原值返回。key 参与种子派生：同一 key 同一种子结果稳定，不同 key 互不相关。 */
    public double perturb(double value, String key) {
        if (!enabled) {
            return value;
        }
        return value + laplace(key);
    }

    /**
     * 计数加噪。结果向下取整且不小于 0：负数人数没有业务含义，
     * 直接暴露还会让调用方误以为查询出错。
     */
    public long perturbCount(long value, String key) {
        if (!enabled) {
            return value;
        }
        long noisy = Math.round(value + laplace(key));
        return Math.max(0L, noisy);
    }

    /**
     * 比例加噪。裁剪到 [0,1]：比率越界会让前端进度条画出负数或超过 100%。
     * 注意裁剪会引入偏差，所以只用于展示口径，不用于再参与后续计算。
     */
    public double perturbRatio(double value, String key) {
        if (!enabled) {
            return value;
        }
        double noisy = value + laplace(key);
        if (noisy < 0d) {
            return 0d;
        }
        return Math.min(noisy, 1d);
    }

    /** 批量计数扰动。key 用统计项名，保证同一项在不同批次的噪声独立于它在 Map 里的顺序。 */
    public Map<String, Long> perturbCounts(Map<String, Long> counts) {
        if (!enabled || counts == null || counts.isEmpty()) {
            return counts;
        }
        Map<String, Long> out = new LinkedHashMap<>();
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            long v = e.getValue() == null ? 0L : e.getValue();
            out.put(e.getKey(), perturbCount(v, e.getKey()));
        }
        return out;
    }

    /** 逆变换采样。u 取 (-0.5, 0.5) 开区间，避免 log(0)。 */
    private double laplace(String key) {
        SplittableRandom random = new SplittableRandom(mix(seed, key));
        double u = random.nextDouble() - 0.5d;
        double b = scale();
        double magnitude = -b * Math.log(1d - 2d * Math.abs(u));
        return u < 0d ? -magnitude : magnitude;
    }

    /** hashCode 相近的字符串会产出相近种子，混一下避免同一批 key 的噪声同向。 */
    private static long mix(long seed, String key) {
        long h = seed * 0x9E3779B97F4A7C15L + (key == null ? 0L : key.hashCode());
        h ^= (h >>> 33);
        h *= 0xff51afd7ed558ccdL;
        h ^= (h >>> 33);
        return h;
    }

    @Override
    public String toString() {
        return "PrivacyGuard{enabled=" + enabled + ", epsilon=" + epsilon
                + ", sensitivity=" + sensitivity + ", scale=" + scale() + "}";
    }
}
