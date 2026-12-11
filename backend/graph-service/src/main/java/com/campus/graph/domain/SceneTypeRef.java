package com.campus.graph.domain;

import com.campus.graph.engine.SceneModel;

/**
 * 由场景配置构建的图类型引用。
 *
 * <p>与 {@link NodeType} 的区别只有来源：一个来自枚举，一个来自配置。
 * 存储层不区分两者，因此新增场景不需要动枚举。
 */
public final class SceneTypeRef implements GraphTypeRef {

    private final String label;
    private final String cnName;
    private final String idPrefix;
    private final String keyProperty;

    public SceneTypeRef(String label, String cnName, String idPrefix, java.util.List<String> businessKey) {
        this.label = label;
        this.cnName = cnName;
        this.idPrefix = idPrefix;
        // 业务主键取第一个：多字段业务键在当前存储实现里没有落点，
        // 与其拼一个假属性名，不如明确只支持单字段主键
        this.keyProperty = businessKey == null || businessKey.isEmpty()
                ? Character.toLowerCase(label.charAt(0)) + label.substring(1) + "Id"
                : businessKey.get(0);
    }

    public static SceneTypeRef of(SceneModel.EntityTypeDef def) {
        return new SceneTypeRef(def.graphLabel(), def.label(), def.idPrefix(), def.businessKey());
    }

    @Override
    public String getLabel() {
        return label;
    }

    @Override
    public String getCnName() {
        return cnName;
    }

    /**
     * 图内全局 id：{@code 类型前缀:业务主键}，再按当前租户加前缀。
     *
     * <p>租户前缀在这里加、不在 DAO 里各加一遍：两处实现迟早跑出两套结果，
     * 而这类问题在原地跑的用例里发现不了。default 租户不加前缀，与改造前逐字节相同。
     */
    @Override
    public String globalId(Object rawId) {
        return GraphIds.apply(idPrefix + ":" + rawId);
    }

    @Override
    public String keyProperty() {
        return keyProperty;
    }

    @Override
    public String toString() {
        return label;
    }
}
