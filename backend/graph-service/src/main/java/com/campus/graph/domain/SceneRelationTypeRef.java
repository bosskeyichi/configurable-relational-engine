package com.campus.graph.domain;

import com.campus.graph.engine.SceneModel;

import java.util.List;

/**
 * 由场景配置构建的关系类型引用。
 *
 * <p>allows 按配置里声明的 from/to 实体清单判断，而不是硬编码某几个场景的特殊规则；
 * 多端关系（如 IN_DEPT 允许课程与教师）在配置里写成数组即可。
 */
public final class SceneRelationTypeRef implements RelationTypeRef {

    private final String key;
    private final String cnName;
    private final List<String> fromLabels;
    private final List<String> toLabels;
    /** 终点类型引用：存储层按它把裸业务主键补成全局 id，不必回查枚举 */
    private final transient GraphTypeRef toType;

    public SceneRelationTypeRef(String key, String cnName, List<String> fromLabels, List<String> toLabels) {
        this(key, cnName, fromLabels, toLabels, null);
    }

    public SceneRelationTypeRef(String key, String cnName, List<String> fromLabels, List<String> toLabels,
                                GraphTypeRef toType) {
        this.key = key;
        this.cnName = cnName;
        this.fromLabels = List.copyOf(fromLabels);
        this.toLabels = List.copyOf(toLabels);
        this.toType = toType;
    }

    public static SceneRelationTypeRef of(SceneModel model, SceneModel.RelationTypeDef def) {
        GraphTypeRef to = null;
        if (!def.to().isEmpty()) {
            to = model.entityByKey(def.to().get(0)).map(SceneTypeRef::of).orElse(null);
        }
        return new SceneRelationTypeRef(def.key(), def.label(),
                def.fromLabels(model), def.toLabels(model), to);
    }

    /**
     * 终点类型。多终点关系（如 IN_DEPT 允许多种起点但终点唯一）取声明里的第一个；
     * 多终点且各不相同的关系需要调用方显式传全局 id，不在这里猜。
     */
    @Override
    public GraphTypeRef resolveTo() {
        return toLabels.size() == 1 ? toType : null;
    }

    @Override
    public String key() {
        return key;
    }

    @Override
    public String getCnName() {
        return cnName;
    }

    @Override
    public String getFrom() {
        return fromLabels.isEmpty() ? "" : fromLabels.get(0);
    }

    @Override
    public String getTo() {
        return toLabels.isEmpty() ? "" : toLabels.get(0);
    }

    @Override
    public boolean allows(GraphTypeRef fromType, GraphTypeRef toType) {
        return fromLabels.contains(fromType.getLabel()) && toLabels.contains(toType.getLabel());
    }

    @Override
    public String toString() {
        return key;
    }
}
