package com.campus.graph.engine;

import com.campus.graph.engine.SceneModel.AttributeDef;

/**
 * 数据分级标识。
 *
 * <p>为什么要有这一层：{@code privacy.piiAttributes} 只回答"这个字段敏不敏感"，
 * 回答不了"它为什么敏感、能脱敏到什么程度"。分级把"为什么"补上，
 * 让展示层能按级别决定是否脱敏、脱敏到哪一档，而不是每个字段单独写 if。
 *
 * <p>级别由属性定义推导，不另外落库：分级是解释，不是数据。同一份属性字典
 * 在任何环境推导出的级别都相同，改口径只改一个方法。
 */
public enum DataLevel {

    /** 公开：场景名、实体标签、关系类型等元数据。 */
    PUBLIC(0),
    /** 内部：聚合后的统计值，不含个体标识。 */
    INTERNAL(1),
    /** 敏感：个体行为属性，能反推到具体人但不含直接身份标识。 */
    SENSITIVE(2),
    /** 个人信息：直接或间接识别到个人的字段，必须脱敏后才能出现在响应里。 */
    PII(3);

    private final int rank;

    DataLevel(int rank) {
        this.rank = rank;
    }

    /** 级别高低。展示层用它做"不低于某级就脱敏"的判断，避免逐级枚举。 */
    public int rank() {
        return rank;
    }

    public boolean atLeast(DataLevel other) {
        return this.rank >= other.rank;
    }

    /**
     * 按属性定义判定级别。
     *
     * <p>判定顺序不能乱：{@code pii=true} 是最强信号，直接定 PII；
     * 之后再按值类型区分。之所以不把 string 类型一律当 PII，
     * 是因为属性字典里的 string 也可能是"任务状态"这类完全公开的枚举值，
     * 一律当 PII 会让脱敏范围失控、把可读字段全变成星号。
     */
    public static DataLevel of(AttributeDef attr) {
        if (attr == null) {
            return PUBLIC;
        }
        if (attr.pii()) {
            return PII;
        }
        String type = attr.valueType() == null ? "" : attr.valueType();
        return switch (type) {
            case "integer", "number", "timestamp" -> SENSITIVE;
            case "string" -> INTERNAL;
            default -> INTERNAL;
        };
    }

    /** 级别对应的脱敏动作。none 表示原样返回，mask/hash 由 SensitiveMasker 执行。 */
    public String defaultMask() {
        return switch (this) {
            case PII -> "mask";
            case SENSITIVE -> "aggregate";
            case INTERNAL -> "none";
            case PUBLIC -> "none";
        };
    }
}
