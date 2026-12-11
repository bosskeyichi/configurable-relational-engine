package com.campus.graph.engine;

/**
 * 数据脱敏级别档（none / basic / strict）。
 *
 * <h3>为什么要有「档」而不是只给一个 epsilon</h3>
 * epsilon 是个没有直觉的量：运维不知道该填 0.1 还是 1。档位把「我要多严」翻译成
 * 一组配套参数（epsilon、脱敏动作、是否启用扰动），改档就等于改口径，
 * 不需要理解拉普拉斯机制。
 *
 * <h3>三档的口径</h3>
 * <table>
 *   <tr><th>档位</th><th>epsilon</th><th>脱敏</th><th>适用</th></tr>
 *   <tr><td>none</td><td>—（不启用）</td><td>不脱敏</td><td>仅限本机开发，不得用于任何真实数据</td></tr>
 *   <tr><td>basic</td><td>1.0</td><td>mask（手机号保留前3后4）</td><td>内部演示、可信网络</td></tr>
 *   <tr><td>strict</td><td>0.1</td><td>hash（不可逆）</td><td>对外展示、跨校联邦</td></tr>
 * </table>
 *
 * <p>epsilon 1.0 与 0.1 的差别不是拍脑袋：噪声尺度 b = 敏感度/epsilon，
 * 计数类敏感度恒为 1，所以 basic 的噪声标准差约 1.41，strict 约 14.1。
 * 后者在几十人量级的统计上已经接近不可用——这正是「更严」的代价，
 * 而档位存在的意义就是让这个代价可见、可选择。
 *
 * <h3>为什么不提供自定义档</h3>
 * 自定义会让「档位」退化成第二个 epsilon 输入框，档位就白设了。
 * 需要精调时直接改 runtime.json 的 epsilon，那是运维动作，不走档位。
 */
public enum PrivacyLevel {

    /** 不启用：输出与改造前逐字节一致。 */
    NONE("none", false, 1.0d, SensitiveMasker.NONE),

    /** 基础：启用扰动，epsilon=1.0，脱敏用 mask。 */
    BASIC("basic", true, 1.0d, SensitiveMasker.MASK),

    /** 严格：启用扰动，epsilon=0.1（噪声大 10 倍），脱敏用 hash。 */
    STRICT("strict", true, 0.1d, SensitiveMasker.HASH);

    private final String code;
    private final boolean perturbEnabled;
    private final double epsilon;
    private final String maskAction;

    PrivacyLevel(String code, boolean perturbEnabled, double epsilon, String maskAction) {
        this.code = code;
        this.perturbEnabled = perturbEnabled;
        this.epsilon = epsilon;
        this.maskAction = maskAction;
    }

    public String code() {
        return code;
    }

    public boolean perturbEnabled() {
        return perturbEnabled;
    }

    public double epsilon() {
        return epsilon;
    }

    public String maskAction() {
        return maskAction;
    }

    /**
     * 解析档位。
     *
     * <p>无法识别时回落到 {@link #NONE} 而不是 {@link #STRICT}：这条选择与
     * {@link SensitiveMasker} 的「未知动作回落到 mask」相反，原因是两者防的东西不同——
     * 脱敏动作写错时多遮一点无害；档位写错时若默认从严，会让整站统计突然全变噪声，
     * 排查成本远高于"多暴露一点"。真正的防线是「生产环境必须显式配置档位」，
     * 不是靠一个默认值。
     *
     * @param raw 配置值，可为 null
     */
    public static PrivacyLevel parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        String v = raw.trim().toLowerCase(java.util.Locale.ROOT);
        for (PrivacyLevel level : values()) {
            if (level.code.equals(v)) {
                return level;
            }
        }
        return NONE;
    }
}
