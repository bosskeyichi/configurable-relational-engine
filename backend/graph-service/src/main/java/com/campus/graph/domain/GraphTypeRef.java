package com.campus.graph.domain;

/**
 * 图类型引用：存储层只认这个接口，不再直接依赖枚举。
 *
 * <p>为什么抽这一层：{@link NodeType} 是 campus 场景的编译期常量，新场景的实体
 * （接单者、任务、围栏）不可能每加一个就改枚举重发版。抽出接口后，
 * 枚举与配置驱动的 {@code SceneTypeRef} 走同一条存储路径，内核代码零分支。
 *
 * <p>约束：实现类的 label / idPrefix 一旦落图就不能改，改了存量节点就成了孤儿。
 * keyProperty 决定业务主键在 Neo4j 里的属性名，也必须与已有数据一致。
 */
public interface GraphTypeRef {

    /** Neo4j 标签，同时作为对外类型标识（如 Student / Worker）。 */
    String getLabel();

    /** 中文名，用于前端展示与日志。 */
    String getCnName();

    /** 图内全局 id：前缀 + ":" + 业务主键，如 S:20210001。 */
    String globalId(Object rawId);

    /** 业务主键在节点属性上的名字，如 studentId。 */
    String keyProperty();
}
