package com.campus.graph.domain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一批图写入，对应"一条事件 = 一个事务"。
 *
 * <p>为什么要成批而不是执行器逐条调存储：attribute.delta 不幂等，
 * 若部分 effect 提交、部分失败，重放会把已提交的部分再做一遍，误差越滚越大。
 * 成批交给存储层，Neo4j 实现用一个事务包住，内存实现用快照回滚。
 *
 * <p>指令用记录表达而不是直接调方法，是为了让存储层能在同一个事务里排布语句，
 * 执行器不需要知道 Cypher。
 */
public final class GraphEffectBatch {

    /**
     * 一条写入指令。kind 取 node.upsert / edge.upsert / edge.close / prop.set / prop.increment。
     *
     * <p>{@code type} 是起点类型，{@code toType} 是终点类型。终点类型必须随指令带过来：
     * 关系可以声明多个候选终点，只有执行器看得到载荷、判得出这次是哪一类；
     * 存储层拿不到那个判断，只能退回关系声明的第一个类型，
     * 与起点的类型来源不一致，写出的边就指向不存在的节点。
     */
    public record Write(String kind, GraphTypeRef type, String nodeId, Map<String, Object> props,
                        RelationTypeRef relation, String fromId, String toId,
                        String validFrom, String validTo, String key, Double delta,
                        GraphTypeRef toType) {

        /** 兼容旧调用：不带终点类型。 */
        public Write(String kind, GraphTypeRef type, String nodeId, Map<String, Object> props,
                     RelationTypeRef relation, String fromId, String toId,
                     String validFrom, String validTo, String key, Double delta) {
            this(kind, type, nodeId, props, relation, fromId, toId, validFrom, validTo, key, delta, null);
        }
    }

    private final List<Write> writes = new ArrayList<>();
    private final List<String> steps = new ArrayList<>();

    public GraphEffectBatch addNode(Write write) {
        writes.add(write);
        steps.add("node.upsert:" + write.type().getLabel() + ":" + write.nodeId());
        return this;
    }

    public GraphEffectBatch addEdge(Write write) {
        writes.add(write);
        steps.add("edge.upsert:" + write.relation().key());
        return this;
    }

    public GraphEffectBatch closeEdge(Write write) {
        writes.add(write);
        steps.add("edge.close:" + write.relation().key());
        return this;
    }

    public GraphEffectBatch setProperty(Write write) {
        writes.add(write);
        steps.add("prop.set:" + write.key());
        return this;
    }

    public GraphEffectBatch incrementProperty(Write write) {
        writes.add(write);
        steps.add("prop.increment:" + write.key());
        return this;
    }

    public List<Write> writes() {
        return Collections.unmodifiableList(writes);
    }

    /** 供审计与断言的可读步骤序列。 */
    public List<String> steps() {
        return Collections.unmodifiableList(steps);
    }

    public boolean isEmpty() {
        return writes.isEmpty();
    }

    public int size() {
        return writes.size();
    }

    public static Write node(GraphTypeRef type, String nodeId, Map<String, Object> props) {
        return new Write("node.upsert", type, nodeId, Map.copyOf(props), null, null, null, null, null, null, null);
    }

    public static Write edge(GraphTypeRef fromType, String fromId, RelationTypeRef rel, String toId,
                             Map<String, Object> props, String validFrom) {
        return new Write("edge.upsert", fromType, fromId, Map.copyOf(props), rel, fromId, toId,
                validFrom, null, null, null, null);
    }

    /** 带终点类型：多候选终点的关系必须走这个，否则存储层猜的类型可能与执行器判的不同。 */
    public static Write edge(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                             GraphTypeRef toType, String toId,
                             Map<String, Object> props, String validFrom) {
        return new Write("edge.upsert", fromType, fromId, Map.copyOf(props), rel, fromId, toId,
                validFrom, null, null, null, toType);
    }

    public static Write close(GraphTypeRef fromType, String fromId, RelationTypeRef rel, String toId,
                              String validTo, Map<String, Object> props) {
        return new Write("edge.close", fromType, fromId, Map.copyOf(props), rel, fromId, toId,
                null, validTo, null, null, null);
    }

    public static Write close(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                              GraphTypeRef toType, String toId,
                              String validTo, Map<String, Object> props) {
        return new Write("edge.close", fromType, fromId, Map.copyOf(props), rel, fromId, toId,
                null, validTo, null, null, toType);
    }

    public static Write set(GraphTypeRef type, String nodeId, String key, Object value) {
        return new Write("prop.set", type, nodeId, new LinkedHashMap<>(Map.of(key, value)),
                null, null, null, null, null, key, null, null);
    }

    public static Write increment(GraphTypeRef type, String nodeId, String key, double delta) {
        return new Write("prop.increment", type, nodeId, Map.of(), null, null, null, null, null, key, delta, null);
    }
}
