package com.campus.graph.dao;

import com.campus.graph.domain.GraphEffectBatch;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.GraphView;
import com.campus.graph.domain.RelationTypeRef;
import com.campus.graph.algorithm.GraphSnapshot;

import java.util.List;
import java.util.Map;

/**
 * 图存储抽象。
 *
 * <p>生产实现为 {@link Neo4jGraphStore}（graph-service 是唯一写者，ADR-07）；
 * {@link InMemoryGraphStore} 用于单元测试、lite 档无 Neo4j 时的降级演示，
 * 以及"算法结果可复现"的对照验证（两套实现跑同一份数据应得到一致结果）。
 *
 * <p><b>写入只允许从本接口进入</b>：其他微服务不得直连 Neo4j。
 */
public interface GraphStore {

    /**
     * 建/更新节点，返回是否新建。
     *
     * <p>类型参数是 {@link GraphTypeRef} 而不是枚举：campus 传枚举、配置驱动的场景传
     * SceneTypeRef，存储层不需要知道当前是哪个业务域。
     */
    boolean upsertNode(GraphTypeRef type, String nodeId, Map<String, Object> props);

    /** 删除节点及其全部关系 */
    boolean deleteNode(GraphTypeRef type, String nodeId);

    /** 建/更新边（两端节点必须已存在，否则返回 false 并记失败审计） */
    boolean upsertEdge(GraphTypeRef fromType, String fromId, RelationTypeRef rel, String toId, Map<String, Object> props);

    /**
     * 建/更新边，终点类型由调用方给出。
     *
     * <p>为什么需要它：关系可以声明多个候选终点（如 GUARANTEES 的终点是 runner 或 requester），
     * 只有引擎在执行期才能根据载荷判出这次到底是哪一类。
     * 存储层拿不到那个判断，只能退回 {@code rel.resolveTo()} 取静态声明的第一个类型——
     * 起点用引擎判的类型、终点用静态取的类型，两边不一致，
     * 写出来的边指向一个不存在的节点（实测报「关系端点不存在」）。
     *
     * <p>默认实现忽略 toType，保持旧行为：只有真正需要区分多候选终点的实现才覆盖它。
     */
    default boolean upsertEdge(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                               GraphTypeRef toType, String toId, Map<String, Object> props) {
        return upsertEdge(fromType, fromId, rel, toId, props);
    }

    /** 关闭最近一段未关闭的边，终点类型由调用方给出。默认实现忽略 toType。 */
    default int closeEdge(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                          GraphTypeRef toType, String toId, String validTo) {
        return closeEdge(fromType, fromId, rel, toId, validTo);
    }

    /**
     * 带终点类型的时序边写入。
     *
     * <p><b>默认实现必须委托给不带终点类型的时序写入，而不是普通写入。</b>
     * 这里曾经写成 {@code return upsertEdge(...)}，结果是 validFrom 被静默丢弃：
     * 调用方以为写了时序边，图里却只有一条没有时间的普通边，
     * 时间窗查询永远看不出差异。症状很隐蔽——写入不报错、边也能查到。
     *
     * <p>为什么不再往 {@code upsertEdge} 里塞时间：普通写入的语义就是「当前状态」，
     * 让它顺带写历史会让两类调用混在一起，排查时分不清是哪种意图。
     */
    default boolean upsertEdgeVersioned(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                                        GraphTypeRef toType, String toId, Map<String, Object> props,
                                        String validFrom) {
        return upsertEdgeVersioned(fromType, fromId, rel, toId, props, validFrom);
    }

    /** 删除某个节点的某类出边 */
    int deleteEdges(GraphTypeRef fromType, String fromId, RelationTypeRef rel);

    /** 子图查询（depth 已由上层限制 ≤2，limit 已限制 ≤500） */
    GraphView findSubgraph(GraphTypeRef centerType, String centerId, int depth, int limit);

    /**
     * 截至某时刻的子图查询。asOf 为 null 时等价于 {@link #findSubgraph}。
     *
     * <p>为什么单开方法而不给 findSubgraph 加参数：它有多个调用点（含前端契约与既有用例），
     * 加参数要改所有调用方。默认实现直接委托当前视图，表示"该存储不支持时间窗"，
     * 调用方据此在 stats 里标记 asOfApplied=false，不假装过滤过。
     *
     * @param asOf 查询截止时刻，只保留 validFrom &lt;= asOf 且（validTo 为空或 validTo &gt; asOf）的边
     */
    default GraphView findSubgraphAsOf(GraphTypeRef centerType, String centerId, int depth, int limit,
                                       java.time.Instant asOf) {
        return findSubgraph(centerType, centerId, depth, limit);
    }

    /**
     * 读节点属性快照；节点不存在返回空 Map。
     *
     * <p>为什么要读：attribute.delta 得把增量合到旧值上，拿不到旧值就只能当绝对覆盖，
     * 连续消费会被压成最后一次的值。返回副本，调用方改它不影响存储。
     */
    Map<String, Object> nodeProps(GraphTypeRef type, String nodeId);

    /**
     * 时序边写入：同一 (from, rel, to) 上允许并存多段，按 validFrom 区分。
     *
     * <p>为什么单开一个方法而不是给 upsertEdge 加参数：它有 9 个调用点，
     * 加参数等于强迫所有调用方传 null 或改签名。默认实现委托旧方法，campus 行为零变化。
     *
     * <p>默认实现不知道时间窗，只能当普通边写；Neo4j 与内存实现覆盖它。
     */
    default boolean upsertEdgeVersioned(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                                        String toId, Map<String, Object> props, String validFrom) {
        return upsertEdge(fromType, fromId, rel, toId, props);
    }

    /**
     * 关闭该配对下最近一段未关闭的边，返回关闭条数。
     *
     * <p>关边不是删边：只写 validTo，历史段留在图里供 asOf 查询。
     * 默认实现返回 0，表示该存储不支持时间窗。
     */
    default int closeEdge(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                          String toId, String validTo) {
        return 0;
    }

    /** 写单个节点属性。key 来自配置，实现必须走参数而不是拼 Cypher。 */
    default boolean setNodeProperty(GraphTypeRef type, String nodeId, String key, Object value) {
        return false;
    }

    /** 按数值增量写属性；不存在的旧值按 0 起算。 */
    default boolean incrementNodeProperty(GraphTypeRef type, String nodeId, String key, double delta) {
        return false;
    }

    /**
     * 原子提交一批写入，对应"一条事件 = 一个事务"。
     *
     * <p>为什么必须原子：attribute.delta 与 metric.observe 不幂等，部分提交后重放会把
     * 已落地的部分再做一遍。实现要么整体成功，要么一条都不留。
     *
     * @return 实际写入条数
     */
    int applyBatch(GraphEffectBatch batch);

    /** 节点是否存在。关系写入前端点校验要它，避免静默建出只有 id 的空壳节点。 */
    boolean nodeExists(GraphTypeRef type, String nodeId);

    /** 加载算法输入快照；edgeTypes 为空表示全部边 */
    GraphSnapshot loadSnapshot(List<String> nodeTypes, List<String> edgeTypes, int maxNodes);

    /** 节点/边规模，供 /actuator 与图未就绪判断 */
    Map<String, Long> counts();

    /**
     * 单个租户的节点数。配额判定走这个口径，{@link #counts()} 留给 /actuator 与图未就绪判断。
     *
     * <p>为什么要单独一个方法而不是给 {@code counts()} 加参数：两个口径的语义不同，
     * 共用一个方法名会让人以为"少传参数等于全库"，而那正是改造前被误用的写法。
     *
     * <p>返回 {@code -1} 表示该实现不支持按租户计数。调用方必须把它当成"数不出来"而不是
     * "0 个节点"——按 0 处理会让配额形同虚设，是最危险的那种静默放宽。
     */
    /**
     * 单个租户的边数。与 {@link #countNodesOfTenant} 对称。
     *
     * <p>为什么单独一个方法而不是复用 {@code counts()}：边 key 是
     * {@code from + sep + rel + sep + to + sep + "vf=" + 段}，租户前缀只出现在 from 段，
     * 全库计数会把别的租户的边也算进来。租户用量页要的是"这个租户占了多少"，不是全库。
     *
     * <p>返回 {@code -1} 表示该实现不支持按租户计边。调用方必须当成"数不出来"而不是 0——
     * 按 0 处理会让用量显示成「不占任何边」，是最危险的那种静默错报。
     */
    default long countEdgesOfTenant(String tenantId) {
        return -1L;
    }

    default long countNodesOfTenant(String tenantId) {
        return -1L;
    }

    /**
     * 单个租户下某类节点的数量（如任务）。
     *
     * <p>与 {@link #countNodesOfTenant} 分开：那个是存储容量口径（这个租户一共有多少点），
     * 这个是业务规模口径（这个租户挂了多少个任务）。接单配额要的是后者——用总点数当任务配额，
     * 拒绝理由会和学生、课程等与接单无关的点挂钩。
     *
     * <p>返回 -1 表示实现不支持，调用方不得当成 0。
     */
    default long countNodesOfType(GraphTypeRef type, String tenantId) {
        return -1L;
    }

    /** 健康探活 */
    boolean ping();

    /** 存储类型标识：neo4j / memory */
    String storeType();
}
