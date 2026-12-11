package com.campus.graph.service;

import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphResultDao;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.SceneRelationTypeRef;
import com.campus.graph.domain.SceneTypeRef;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RelationType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 全量图重建（架构 §5.2 {@code GraphExportJob}：每日 03:00 由 spark 导出后触发）。
 *
 * <p>这是"多维关系导入"的服务端入口：学生-课程-教师-社团-宿舍五类实体 +
 * TAKES/TEACHES/JOINS/LIVES_IN/ROOMMATE/BELONGS_TO/IN_DEPT/PREREQUISITE 八类关系。
 *
 * <p>数据来源有两个：Spark 作业导出的 CSV（full 档，走 Neo4j {@code LOAD CSV} 或本服务的
 * {@code /api/graph/admin/reload}），以及这里提供的 <b>进程内批量导入</b>（lite 档 / 单测 / 演示）。
 * 两条路径共用同一套 {@link GraphStore} 写入方法，因此"单写者原则"不会被绕开。
 */
@Service
public class GraphBulkLoadService {

    private static final Logger log = LoggerFactory.getLogger(GraphBulkLoadService.class);

    private final GraphStore graphStore;
    private final GraphResultDao resultDao;
    private final GraphProperties props;
    /** 租户配额。为 null 时不启用配额判定，行为与改造前一致（旧调用方与单测不必改构造）。 */
    private final TenantQuotaService quotaService;

    public GraphBulkLoadService(GraphStore graphStore, GraphResultDao resultDao, GraphProperties props) {
        this(graphStore, resultDao, props, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public GraphBulkLoadService(GraphStore graphStore, GraphResultDao resultDao, GraphProperties props,
                                TenantQuotaService quotaService) {
        this.graphStore = graphStore;
        this.resultDao = resultDao;
        this.props = props;
        this.quotaService = quotaService;
    }

    /**
     * 批量导入一个数据集（供 spark 导出后的落库、以及演示数据初始化）。
     *
     * <p>导入顺序固定：院系 → 专业 → 学生 → 教师 → 课程 → 社团 → 宿舍 → 关系，
     * 保证边写入时两端节点已存在（Neo4j MERGE 的 MATCH 语义需要）。
     */
    public Map<String, Object> importDataset(GraphDataset dataset) {
        // 通用数据集优先：非空说明调用方给的是「按 graphLabel 组织的任意场景数据」，
        // 不是 campus 那套固定字段。走通用分支，避免把 service-dispatch 的数据
        // 硬塞进 depts/students 字段里（那些字段里根本没有 requester/worker）。
        if (dataset.getGenericNodes() != null && !dataset.getGenericNodes().isEmpty()) {
            return importGeneric(dataset);
        }
        // 配额在写之前判：批量导入是"全有或全无"的动作，写到一半被拒会留下半张图，
        // 而半张图既不能查询也不能重跑（重复导入会与已写入部分冲突）
        if (quotaService != null) {
            long adding = dataset.getDepts().size() + dataset.getMajors().size() + dataset.getStudents().size()
                    + dataset.getTeachers().size() + dataset.getCourses().size() + dataset.getClubs().size()
                    + dataset.getDorms().size();
            quotaService.assertNodeQuota(com.campus.graph.engine.TenantContext.currentOrDefault(), adding);
        }
        long start = System.currentTimeMillis();
        Map<String, Integer> stat = new LinkedHashMap<>();
        stat.put("dept", loadNodes(NodeType.DEPT, dataset.getDepts()));
        stat.put("major", loadNodes(NodeType.MAJOR, dataset.getMajors()));
        stat.put("student", loadNodes(NodeType.STUDENT, dataset.getStudents()));
        stat.put("teacher", loadNodes(NodeType.TEACHER, dataset.getTeachers()));
        stat.put("course", loadNodes(NodeType.COURSE, dataset.getCourses()));
        stat.put("club", loadNodes(NodeType.CLUB, dataset.getClubs()));
        stat.put("dorm", loadNodes(NodeType.DORM, dataset.getDorms()));

        int edges = 0;
        edges += loadEdges(NodeType.STUDENT, dataset.getTakes(), RelationType.TAKES);
        edges += loadEdges(NodeType.TEACHER, dataset.getTeaches(), RelationType.TEACHES);
        edges += loadEdges(NodeType.STUDENT, dataset.getJoins(), RelationType.JOINS);
        edges += loadEdges(NodeType.STUDENT, dataset.getLivesIn(), RelationType.LIVES_IN);
        edges += loadEdges(NodeType.STUDENT, dataset.getRoommates(), RelationType.ROOMMATE);
        edges += loadEdges(NodeType.STUDENT, dataset.getBelongsTo(), RelationType.BELONGS_TO);
        edges += loadEdges(NodeType.COURSE, dataset.getCourseInDept(), RelationType.IN_DEPT);
        edges += loadEdges(NodeType.COURSE, dataset.getPrerequisites(), RelationType.PREREQUISITE);
        int totalEdges = edges;

        long cost = System.currentTimeMillis() - start;
        resultDao.logSync("BATCH", "ALL", null, totalEdges, "BATCH", true, null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nodes", stat);
        out.put("edges", totalEdges);
        out.put("costMs", cost);
        out.put("store", graphStore.storeType());
        log.info("全量图导入完成 nodes={} edges={} cost={}ms", stat, totalEdges, cost);
        return out;
    }

    /**
     * 加载算法输入快照（供 PageRank/LPA/WCC/推荐使用）。
     *
     * @param maxNodes 0 表示用配置里的默认上限（{@code graph.query.max-nodes * 40}），
     *                 非 0 表示显式限制节点数（lite 档抽样图用）
     */
    public GraphSnapshot loadSnapshot(List<String> nodeTypes, List<String> edgeTypes, int maxNodes) {
        int limit = maxNodes > 0 ? maxNodes : props.getQuery().getMaxNodes() * 40;
        return graphStore.loadSnapshot(nodeTypes, edgeTypes, limit);
    }

    /**
     * 清空某类节点（演示前重置）。删节点会连带删除其全部关系（DETACH 语义）。
     *
     * @return 删除的关系条数
     */
    public int purgeType(NodeType type) {
        // 通过快照拿到该类型的全部 id 再逐个删除，避免在存储层暴露批量删除能力
        GraphSnapshot snapshot = graphStore.loadSnapshot(List.of(type.name()), null, 0);
        int removedEdges = 0;
        for (String gid : snapshot.nodeIdsOfType(type.getLabel())) {
            for (RelationType rel : RelationType.values()) {
                try {
                    removedEdges += graphStore.deleteEdges(type, rawId(gid), rel);
                } catch (Exception ignore) {
                    // 端点类型不匹配时忽略
                }
            }
            graphStore.deleteNode(type, rawId(gid));
        }
        return removedEdges;
    }

    /**
     * 通用导入：按 graphLabel 写节点，按 relation key 写边。
     *
     * <p>与 {@link #importDataset} 的 campus 分支并存：那条路径用 NodeType/RelationType
     * 枚举，这条只用字符串标签。加新场景包不需要动这里。
     *
     * <p>边分两轮写：先把全部节点落库，再连边——单轮写法在「边的终点还没写」时
     * 会返回 false（存储层要求两端节点已存在），边就静默丢了。
     */
    private Map<String, Object> importGeneric(GraphDataset dataset) {
        long start = System.currentTimeMillis();
        // Map<String,Object> 而非 <String,Integer>：stat 里除计数外还有 store/costMs
        Map<String, Object> stat = new LinkedHashMap<>();
        int totalNodes = 0;
        // 第一轮：全部节点
        for (Map.Entry<String, List<GraphDataset.NodeRow>> entry : dataset.getGenericNodes().entrySet()) {
            String label = entry.getKey();
            /* 用场景配置里的真实 idPrefix，不能传空串：
             * 全局 id = idPrefix + ":" + rawId，业务层（OrderStoryService 等）
             * 按配置前缀拼 id 去查节点，前缀不一致就查不到——
             * 实测表现为「图里有节点，发布任务却报『起点节点不存在』」。 */
            String prefix = dataset.getGenericIdPrefixes().getOrDefault(label, "");
            GraphTypeRef typeRef = new SceneTypeRef(label, label, prefix, List.of());
            int n = 0;
            for (GraphDataset.NodeRow row : entry.getValue()) {
                /* 统计口径是「写入成功」，不是「新建」：upsertNode 返回 created，
                 * 节点已存在时返回 false——但那次调用仍然把属性写进去了。
                 * 按 created 计数会让「重新灌同一场景」显示 0 个节点，
                 * 实测就是这样：生成 100 个、导入报 0 个、边 137 条全成功，
                 * 前端据此判断「图里没有组织数据」。 */
                graphStore.upsertNode(typeRef, row.getId(), row.getProps());
                n++;
            }
            stat.put(label, n);
            totalNodes += n;
        }
        // 第二轮：全部边
        int edgeCount = 0;
        for (GraphDataset.GenericEdge e : dataset.getGenericEdges()) {
            // 端点也必须带真实前缀，否则 resolveTargetId 算出的 gid 与节点 gid 不一致
            String fromPrefix = dataset.getGenericIdPrefixes().getOrDefault(e.getFromLabel(), "");
            String toPrefix = dataset.getGenericIdPrefixes().getOrDefault(e.getToLabel(), "");
            GraphTypeRef fromRef = new SceneTypeRef(e.getFromLabel(), e.getFromLabel(), fromPrefix, List.of());
            GraphTypeRef toRef = new SceneTypeRef(e.getToLabel(), e.getToLabel(), toPrefix, List.of());
            /* 关系用 SceneRelationTypeRef，并且必须显式交出目标类型 toRef。
             * 原因：存储层算 to 的 gid 走 resolveTargetId → rel.resolveTo()，
             * 拿不到目标类型时会退回 NodeType.of(rel.getTo())；
             * 而配置驱动场景的 getTo() 是空列表，最终 to 保持裸 id、没有前缀，
             * 与建节点时的 gid 不一致 → upsertEdge 判定「端点不存在」返回 false，边全部丢失。
             * 实测症状：灌 100 个节点、0 条边。 */
            SceneRelationTypeRef relRef = new SceneRelationTypeRef(
                    e.getRelation(), e.getRelation(),
                    List.of(e.getFromLabel()), List.of(e.getToLabel()), toRef);
            try {
                /* toRef 一起传下去。它在上面已经按数据集的前缀构造好了，
                 * 不传的话存储层会重新走 resolveTargetId 去猜；
                 * 现在能跑通只是恰好猜对了回退路径，换个配置就会静默错位。
                 * validFrom 为空表示静态归属（取件点、技能要求这类），不做时间窗过滤。 */
                boolean hasVf = e.getValidFrom() != null && !e.getValidFrom().isBlank();
                boolean ok = !hasVf
                        ? graphStore.upsertEdge(fromRef, e.getFromId(), relRef, toRef, e.getToId(), e.getProps())
                        : graphStore.upsertEdgeVersioned(fromRef, e.getFromId(), relRef, toRef,
                                e.getToId(), e.getProps(), e.getValidFrom());
                if (ok) {
                    edgeCount++;
                }
            } catch (RuntimeException ex) {
                // 单条边失败不中断整批：端点类型不匹配属配置问题，
                // 记一条日志继续，返回的 edges 计数如实反映实际写入量
                log.warn("通用导入：边 {} {}->{} 写入失败：{}",
                        e.getRelation(), e.getFromId(), e.getToId(), ex.getMessage());
            }
        }
        stat.put("edges", edgeCount);
        stat.put("costMs", (int) (System.currentTimeMillis() - start));
        /* 用存储实现自报的类型，不用配置里的 neo4j uri：
         * 之前这里读 props.getNeo4j().getUri()，即使实际写的是内存图也会显示
         * bolt://localhost:7687，排查时会以为连的是 Neo4j 而实际不是。
         * 与 importDataset 主分支同一口径（graphStore.storeType()）。 */
        stat.put("store", graphStore.storeType());
        log.info("通用导入完成：{} 个节点 {} 条边，耗时 {}ms", totalNodes, edgeCount, stat.get("costMs"));
        return stat;
    }

    /**
     * 按场景模型清空图：用于场景热切换。
     *
     * <p>为什么不复用 {@link #purgeType(NodeType)}：那个方法收的是编译期枚举
     * {@code NodeType}，只覆盖 campus 场景的 7 个类型。切到 service-dispatch 后
     * 旧场景的 Student/Course 等标签在新场景里没有定义，枚举里也找不到，
     * 于是「清不干净」——孤儿节点留在库里，新场景的查询会把它们当成未知类型。
     *
     * <p>这里改成按 graphLabel 清：graphLabel 就是图库里的节点标签，
     * 与场景配置一一对应，不依赖 Java 枚举。传入旧场景与目标场景的并集，
     * 保证两边用过的标签都被清掉。
     *
     * @param graphLabels 要清空的节点标签集合
     * @return {nodes, edges} 删除数量
     */
    public java.util.Map<String, Integer> purgeByGraphLabels(java.util.Collection<String> graphLabels) {
        int nodes = 0;
        int edges = 0;
        if (graphLabels == null || graphLabels.isEmpty()) {
            return java.util.Map.of("nodes", 0, "edges", 0);
        }
        for (String label : graphLabels) {
            GraphSnapshot snapshot = graphStore.loadSnapshot(List.of(label), null, 0);
            for (String gid : snapshot.nodeIdsOfType(label)) {
                /* idPrefix 必须从 gid 里解析出来，不能传空串。
                 *
                 * deleteNode 内部会调 type.globalId(rawId) 重新拼一次 gid，
                 * 传空 prefix 就得到 ":0001"，而存储里是 "E:0001"——删不掉，
                 * 但 deleteNode 返回的 false 被忽略，调用方看到的是「清理成功」。
                 * 实测表现：切场景返回 purged=true 并列出 10 个标签，节点数一个没少。
                 *
                 * gid 形如 "E:0001"，冒号前就是该类型的 idPrefix。 */
                String prefix = gid.contains(":") ? gid.substring(0, gid.indexOf(':')) : "";
                GraphTypeRef typeRef = new SceneTypeRef(label, label, prefix, List.of());
                if (graphStore.deleteNode(typeRef, rawId(gid))) {
                    nodes++;
                }
            }
        }
        return java.util.Map.of("nodes", nodes, "edges", edges);
    }

    private String rawId(String gid) {
        int idx = gid.indexOf(':');
        return idx < 0 ? gid : gid.substring(idx + 1);
    }

    private int loadNodes(NodeType type, List<GraphDataset.NodeRow> rows) {
        int n = 0;
        for (GraphDataset.NodeRow row : rows) {
            if (graphStore.upsertNode(type, row.getId(), row.getProps())) {
                n++;
            } else {
                n++;
            }
        }
        return n;
    }

    /**
     * 批量写边。
     *
     * <p>带 validFrom 的行走时序写入，这样同一对节点可以在不同时间段存在多段关系，
     * 时间窗查询才看得出前后差异。不带 validFrom 的行走普通写入（一直是同一条边）。
     *
     * <p>为什么不在这一层统一补一个时间：批量灌入的数据本身没有业务时间，
     * 硬塞一个「现在」只是把缺失藏起来。时间由数据源给，给了才用。
     */
    private int loadEdges(NodeType fromType, List<GraphDataset.EdgeRow> rows, RelationType rel) {
        int n = 0;
        for (GraphDataset.EdgeRow row : rows) {
            boolean ok = row.getValidFrom() == null || row.getValidFrom().isBlank()
                    ? graphStore.upsertEdge(fromType, row.getFrom(), rel, row.getTo(), row.getProps())
                    : graphStore.upsertEdgeVersioned(fromType, row.getFrom(), rel, row.getTo(),
                            row.getProps(), row.getValidFrom());
            if (ok) {
                n++;
            }
        }
        return n;
    }
}
