package com.campus.graph.domain;

/**
 * 图关系类型引用：存储层只认这个接口。
 *
 * <p>与 {@link GraphTypeRef} 同理——关系 key 一旦落进图库就是边类型，不能再靠枚举
 * 编译期常量来枚举穷所有业务域。campus 用枚举、新场景用配置，存储层写法一致。
 */
public interface RelationTypeRef {

    /** 图内边类型名，也是对外的关系标识（如 TAKES / ACCEPTS）。 */
    String key();

    /** 中文名，用于展示。 */
    String getCnName();

    /** 起点类型标签，可能多个时由上层用 allows 判断。 */
    String getFrom();

    /** 终点类型标签。 */
    String getTo();

    /** 两端类型是否允许。配置驱动的实现按 from/to 列表判断，不认识的组合返回 false。 */
    boolean allows(GraphTypeRef fromType, GraphTypeRef toType);

    /**
     * 解析终点类型。存储层拼 Cypher 需要标签与业务主键属性名，而关系只声明了标签。
     * 返回 null 表示实现方不知道，调用方退回枚举查找。
     */
    default GraphTypeRef resolveTo() {
        return null;
    }
}
