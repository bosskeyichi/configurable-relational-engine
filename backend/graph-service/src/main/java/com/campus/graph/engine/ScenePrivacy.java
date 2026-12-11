package com.campus.graph.engine;

import com.campus.graph.engine.SceneConfigLoader.PrivacyConfig;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 隐私能力门面：把运行时配置、扰动器、脱敏规则与数据分级装到一起，供接口层调用。
 *
 * <p>为什么不把这些逻辑分散到各控制器：开关判断如果每处各写一遍，
 * 迟早出现"统计接口脱了、导出接口没脱"。门面是唯一入口，改口径只改这里。
 *
 * <p>默认关闭：{@link #fromRuntime} 拿到 disabled 配置时，{@link #guard()} 返回
 * 不做任何变换的实例，{@link #mask} 按场景配置原来的 {@code privacy.mask} 处理，
 * 因此改造前的输出逐字节一致。
 */
public final class ScenePrivacy {

    private static final ScenePrivacy OFF =
            new ScenePrivacy(PrivacyGuard.DISABLED, PrivacyConfig.disabled(),
                    PrivacyLevel.NONE, new PrivacyBudget(PrivacyBudget.DEFAULT_TOTAL));

    private final PrivacyGuard guard;
    private final PrivacyConfig config;
    /** 脱敏级别档。与 epsilon 是同一件事的两种表达：档位决定 epsilon，epsilon 可单独覆盖。 */
    private final PrivacyLevel level;
    /** 隐私预算账本。按统计项分段记账，耗尽后拒绝加噪。 */
    private final PrivacyBudget budget;

    private ScenePrivacy(PrivacyGuard guard, PrivacyConfig config,
                         PrivacyLevel level, PrivacyBudget budget) {
        this.guard = guard;
        this.config = config;
        this.level = level;
        this.budget = budget;
    }

    public PrivacyLevel level() {
        return level;
    }

    public PrivacyBudget budget() {
        return budget;
    }

    /**
     * 聚合统计加噪的唯一入口。
     *
     * <h3>为什么只允许聚合值走这里</h3>
     * 差分隐私保护的是「个体是否在数据集里」这件事。给<b>聚合值</b>加噪能做到这一点；
     * 给<b>个体画像</b>加噪做不到——个体画像里每一行就是一个人，加噪后的数字仍然指向
     * 那一个人，噪声只是让这个人的画像变脏，隐私收益为零而可用性归零。
     *
     * <p>所以本方法签名里没有"个体"这个概念：调用方传进来的是"某个统计项的值"，
     * 个体画像路径（画像报告、单人查询）<b>不得</b>调用它。
     * {@link #assertAggregateOnly(String)} 在运行期把这条约束变成可检的失败，
     * 而不是只写在文档里。
     *
     * <p>预算耗尽时返回 {@code null}：调用方据此<b>不下发该统计值</b>，
     * 而不是下发一个没有隐私保证的数字。
     *
     * @param key   统计项标识（同时用于预算记账与噪声派生）
     * @param value 真值
     * @return 加噪后的值；未启用扰动时返回真值；预算耗尽时返回 null
     */
    public Double perturbAggregate(String key, double value) {
        assertAggregateOnly(key);
        if (!guard.enabled()) {
            return value;
        }
        PrivacyBudget.Grant grant = budget.tryConsume(key);
        if (!grant.granted()) {
            // 预算耗尽：不给数字。给一个"看起来正常"的数字会让调用方以为它仍有 DP 保证
            return null;
        }
        return guard.perturb(value, key);
    }

    /** 计数版。预算耗尽返回 null，语义同上。 */
    public Long perturbAggregateCount(String key, long value) {
        assertAggregateOnly(key);
        if (!guard.enabled()) {
            return value;
        }
        PrivacyBudget.Grant grant = budget.tryConsume(key);
        if (!grant.granted()) {
            return null;
        }
        return guard.perturbCount(value, key);
    }

    /**
     * 一次请求扣一次预算，再对该请求内的多个字段分别加噪。
     *
     * <p>为什么不能按字段各自扣：串行组合的记账单位是<b>查询</b>，不是返回字段。
     * 一次 overview 返回 nodeCount 与 edgeCount 两个数，按字段扣就是扣两次，
     * 相当于把同一个查询算成两个查询——预算消耗翻倍，调用方能查的次数减半。
     * 反过来若两个字段共用一次申请，任一个超限就得整体拒绝，语义也更清楚。
     *
     * @return 加噪后的值；预算不足时返回 null，调用方据此不下发该组统计
     */
    public Map<String, Long> perturbAggregateCounts(String key, Map<String, Long> values) {
        assertAggregateOnly(key);
        if (values == null || values.isEmpty()) {
            return values;
        }
        if (!guard.enabled()) {
            return values;
        }
        PrivacyBudget.Grant grant = budget.tryConsume(key);
        if (!grant.granted()) {
            return null;
        }
        Map<String, Long> out = new java.util.LinkedHashMap<>();
        values.forEach((field, v) -> out.put(field,
                guard.perturbCount(v == null ? 0L : v, key + ":" + field)));
        return out;
    }

    /**
     * 个体标识前缀：出现这些前缀的 key 一律拒绝加噪。
     *
     * <p>用前缀而不是白名单：白名单要求调用方先登记，漏登记就漏了保护；
     * 黑名单会在新加一个个体路径时默认放行。两者都不理想，这里选黑名单 + 显式命名约定，
     * 因为个体路径的数量远少于聚合路径，约定更容易被记住。
     */
    private static final String[] INDIVIDUAL_PREFIXES = {
            "student:", "portrait:", "worker:", "user:", "person:", "individual:"
    };

    /**
     * 断言只对聚合值加噪。
     *
     * @throws IllegalArgumentException key 看起来指向个体
     */
    static void assertAggregateOnly(String key) {
        if (key == null) {
            throw new IllegalArgumentException("统计项 key 不能为空：预算记账与噪声派生都要用它");
        }
        String k = key.trim().toLowerCase(java.util.Locale.ROOT);
        for (String prefix : INDIVIDUAL_PREFIXES) {
            if (k.startsWith(prefix)) {
                throw new IllegalArgumentException(
                        "拒绝给个体数据加噪：key=" + key + " 指向单个个体。"
                                + "差分隐私只保护聚合统计——给个体加噪不减少隐私泄漏，只会破坏画像可用性");
            }
        }
    }

    public static ScenePrivacy disabled() {
        return OFF;
    }

    /** 运行时配置为空按关闭处理：缺配置不等于"默认开启隐私扰动"。 */
    public static ScenePrivacy fromRuntime(SceneConfigLoader.RuntimeConfig runtime) {
        if (runtime == null) {
            return OFF;
        }
        PrivacyConfig config = runtime.privacy() == null ? PrivacyConfig.disabled() : runtime.privacy();
        return new ScenePrivacy(PrivacyGuard.of(config.enabled(), config.epsilon(),
                config.sensitivity(), config.seed()), config, PrivacyLevel.NONE,
                new PrivacyBudget(PrivacyBudget.DEFAULT_TOTAL));
    }

    /**
     * 按脱敏级别档构建。
     *
     * <p>档位决定 epsilon 与脱敏动作；{@code config} 里的 epsilon 被档位覆盖，
     * 其余（sensitivity / seed / maskAction 之外的开关）沿用配置。
     * 这样「改档」是一个动作，不需要同时改三处参数还担心它们不一致。
     *
     * @param totalBudget 隐私总预算，null 用默认值
     */
    public static ScenePrivacy fromLevel(PrivacyConfig base, PrivacyLevel level, Double totalBudget) {
        PrivacyLevel effective = level == null ? PrivacyLevel.NONE : level;
        PrivacyConfig config = base == null ? PrivacyConfig.disabled() : base;
        PrivacyConfig effectiveConfig = new PrivacyConfig(
                effective.perturbEnabled(),
                effective.epsilon(),
                config.sensitivity(),
                effective.perturbEnabled() ? effective.maskAction() : config.maskAction(),
                config.seed());
        PrivacyGuard guard = PrivacyGuard.of(effectiveConfig.enabled(), effectiveConfig.epsilon(),
                effectiveConfig.sensitivity(), effectiveConfig.seed());
        double total = totalBudget == null || !(totalBudget > 0d)
                ? PrivacyBudget.DEFAULT_TOTAL : totalBudget;
        return new ScenePrivacy(guard, effectiveConfig, effective, new PrivacyBudget(total));
    }

    public PrivacyGuard guard() {
        return guard;
    }

    public PrivacyConfig config() {
        return config;
    }

    public boolean perturbEnabled() {
        return guard.enabled();
    }

    /**
     * 字段脱敏。分级决定默认动作，运行时配置可以整体覆盖。
     *
     * <p>整体关闭时原样返回：改造前没有任何脱敏调用点，关闭态若还偷偷脱敏，
     * 就会让"默认关闭不影响现有输出"这句话变成假的。脱敏是隐私能力的一部分，
     * 跟着同一个开关走。
     *
     * <p>开启后覆盖方向只允许"更严"：配置成 none 时，PII 级别仍强制 mask。
     * 理由：把开关交给运行环境是为了应急能收紧，不该成为漏出原文的通道。
     */
    public String mask(String value, DataLevel level) {
        if (value == null || !config.enabled() || dataLevelIsPublic(level)) {
            return value;
        }
        DataLevel effective = level == null ? DataLevel.PII : level;
        if (effective != DataLevel.PII && SensitiveMasker.NONE.equals(config.maskAction())) {
            return value;
        }
        String action = SensitiveMasker.NONE.equals(config.maskAction())
                ? SensitiveMasker.MASK
                : config.maskAction();
        return SensitiveMasker.apply(value, action);
    }

    /** 按属性定义脱敏：分级由定义推导，调用方不必自己判断。 */
    public String maskAttribute(String value, SceneModel.AttributeDef attr) {
        return mask(value, DataLevel.of(attr));
    }

    /** 属性 key 在场景字典里查不到时按 PII 处理：未知字段宁可多遮。 */
    public String maskByKey(String value, SceneModel scene, String attributeKey) {
        if (scene == null || attributeKey == null) {
            return mask(value, DataLevel.PII);
        }
        return scene.attributes().stream()
                .filter(attr -> attributeKey.equals(attr.key()))
                .findFirst()
                .map(attr -> maskAttribute(value, attr))
                .orElseGet(() -> mask(value, DataLevel.PII));
    }

    private static boolean dataLevelIsPublic(DataLevel level) {
        return level == null || level == DataLevel.PUBLIC;
    }

    /**
     * 对外展示的状态。不返回 seed：种子只影响可复现性，对外没有用处，
     * 而暴露它就等于告诉对方"按这个种子能反推我加的噪声"。
     */
    public Map<String, Object> describe() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("perturbEnabled", config.enabled());
        out.put("epsilon", config.epsilon());
        out.put("sensitivity", config.sensitivity());
        out.put("noiseScale", round(guard.scale()));
        out.put("maskAction", config.maskAction());
        out.put("level", level.code());
        out.put("budget", budget.describe());
        // 个体边界显式下发：调用方与运维都该看到"这个开关不影响个体画像"
        out.put("individualPerturbation", "disabled");
        out.put("individualNote", "差分隐私只保护聚合统计；个体画像不加噪，加噪不减少泄漏只会破坏可用性");
        return out;
    }

    private static double round(double v) {
        return Math.round(v * 10000d) / 10000d;
    }
}
