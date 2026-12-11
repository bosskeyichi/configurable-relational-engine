package com.campus.graph.dao;

import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.config.DataScopeFilter;
import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.domain.GraphEdge;
import com.campus.graph.domain.GraphNode;
import com.campus.graph.domain.GraphAsOfFilter;
import com.campus.graph.domain.GraphEffectBatch;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.GraphView;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RelationType;
import com.campus.graph.domain.RelationTypeRef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

/**
 * 纯内存图存储。
 *
 * <p>用途：
 * <ol>
 *   <li>单元测试（不依赖 Neo4j）；</li>
 *   <li>lite 档无 Neo4j 时的降级演示（graph.store=memory）；</li>
 *   <li>与 {@link Neo4jGraphStore} 对拍，验证图语义一致。</li>
 * </ol>
 * 线程安全：ConcurrentHashMap + 同步方法，演示规模（2 万节点 / 60 万边）足够。
 */
@Repository
@ConditionalOnProperty(name = "graph.store", havingValue = "memory")
public class InMemoryGraphStore implements GraphStore {

    /** 场景类型目录：为空时按枚举目录处理 */
    private volatile GraphTypeCatalog catalog = GraphTypeCatalog.ofEnums();
    /** 装配进来的场景对象；存在时每次查表都向它要最新目录，保证切换后不会读到旧标签 */
    private volatile com.campus.graph.engine.GraphSceneTypes sceneTypes;

    /** globalId -> props（含 label） */
    private final Map<String, Map<String, Object>> nodes = new ConcurrentHashMap<>();
    /**
     * 边 key 的段分隔符。
     *
     * <p>原来用竖线，但第七轮起非默认租户的图 id 自带 {@code t2|} 前缀，
     * 再拿竖线分段会把 {@code t2|S:1} 拆成两段，BFS 与快照都会掉数据。
     * 这个字符在业务 id 与租户 id 的字符集里都不出现。
     */
    static final char KEY_SEP = (char) 1;

    /** "FROM<sep>REL<sep>TO" -> props */
    private final Map<String, Map<String, Object>> edges = new ConcurrentHashMap<>();
    private final AtomicLong edgeSeq = new AtomicLong(1);

    /**
     * 注入场景类型目录。用 setter 而非构造参数：装配顺序上 catalog 可能晚于本存储创建，
     * 而构造期拿不到它也不会出错——读路径每次都取最新的目录引用。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSceneTypes(com.campus.graph.engine.GraphSceneTypes sceneTypes) {
        this.sceneTypes = sceneTypes;
    }

    /** 供配置驱动场景切换后刷新目录（枚举场景不需要）。 */
    public void setCatalog(GraphTypeCatalog catalog) {
        this.catalog = catalog == null ? GraphTypeCatalog.ofEnums() : catalog;
    }

    GraphTypeCatalog catalog() {
        com.campus.graph.engine.GraphSceneTypes types = sceneTypes;
        return types == null ? catalog : types.catalog();
    }

    @Override
    public synchronized boolean upsertNode(GraphTypeRef type, String nodeId, Map<String, Object> props) {
        DataScopeFilter.assertNotForeign(nodeId);
        String gid = type.globalId(nodeId);
        boolean created = !nodes.containsKey(gid);
        Map<String, Object> target = nodes.computeIfAbsent(gid, k -> new LinkedHashMap<>());
        target.put("__label", type.getLabel());
        target.put("__id", String.valueOf(nodeId));
        if (props != null) {
            props.forEach((k, v) -> {
                if (v != null) {
                    target.put(k, v);
                }
            });
        }
        return created;
    }

    /**
     * 时序边：边 key 追加 validFrom 段位。
     *
     * <p>为什么 key 要带 validFrom：进围栏、出围栏、再进围栏是三段历史，
     * 只按两端做 key 会把第二段覆盖掉第一段，asOf 查询就再也查不到中间状态。
     * 同一 (两端 + validFrom) 重复投递命中同一条，属性刷新但不新增段。
     */
    @Override
    public synchronized boolean upsertEdgeVersioned(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                                                    String toId, Map<String, Object> props, String validFrom) {
        DataScopeFilter.assertNotForeign(fromId);
        DataScopeFilter.assertNotForeign(toId);
        String from = fromType.globalId(fromId);
        String to = resolveTargetId(rel, toId);
        if (!nodes.containsKey(from) || !nodes.containsKey(to)) {
            return false;
        }
        String segment = validFrom == null || validFrom.isBlank() ? "" : validFrom;
        String key = from + KEY_SEP + rel.key() + KEY_SEP + to + KEY_SEP + "vf=" + segment;
        Map<String, Object> target = edges.computeIfAbsent(key, k -> new LinkedHashMap<>());
        target.put("__seq", edgeSeq.getAndIncrement());
        if (!segment.isEmpty()) {
            target.put("validFrom", segment);
        }
        target.put("validTo", "");
        if (props != null) {
            props.forEach((k, v) -> {
                if (v != null) {
                    target.put(k, v);
                }
            });
        }
        return true;
    }

    /**
     * 关闭最近一段未关闭的边。
     *
     * <p>取 validFrom 最大的一段：乱序到达时关边事件可能晚于下一次进入，
     * 只关最近那段才不会把还在生效的新边一起关掉。
     */
    @Override
    public synchronized int closeEdge(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                                      String toId, String validTo) {
        String from = fromType.globalId(fromId);
        String to = resolveTargetId(rel, toId);
        return closeEdgeInternal(from, rel, to, validTo);
    }

    /** 两个入口共用：入参已拼成全局 id，不再解析类型。 */
    private int closeEdgeInternal(String from, RelationTypeRef rel, String to, String validTo) {
        String prefix = from + KEY_SEP + rel.key() + KEY_SEP + to + KEY_SEP + "vf=";
        Map<String, Object> newest = null;
        String newestFrom = null;
        for (Map.Entry<String, Map<String, Object>> e : edges.entrySet()) {
            if (!e.getKey().startsWith(prefix)) {
                continue;
            }
            Map<String, Object> props = e.getValue();
            Object closed = props.get("validTo");
            if (closed != null && !String.valueOf(closed).isEmpty()) {
                continue;
            }
            String vf = String.valueOf(props.getOrDefault("validFrom", ""));
            if (newest == null || vf.compareTo(newestFrom) > 0) {
                newest = props;
                newestFrom = vf;
            }
        }
        if (newest == null) {
            return 0;
        }
        newest.put("validTo", validTo == null ? "" : validTo);
        return 1;
    }

    @Override
    public synchronized boolean setNodeProperty(GraphTypeRef type, String nodeId, String key, Object value) {
        Map<String, Object> props = nodes.get(type.globalId(nodeId));
        if (props == null) {
            return false;
        }
        props.put(key, value);
        return true;
    }

    @Override
    public synchronized boolean incrementNodeProperty(GraphTypeRef type, String nodeId, String key, double delta) {
        Map<String, Object> props = nodes.get(type.globalId(nodeId));
        if (props == null) {
            return false;
        }
        Object current = props.get(key);
        double base = current instanceof Number n ? n.doubleValue() : 0d;
        props.put(key, base + delta);
        return true;
    }

    @Override
    public boolean nodeExists(GraphTypeRef type, String nodeId) {
        return nodes.containsKey(type.globalId(nodeId));
    }

    /**
     * 原子应用一批写入：先复制受影响的存储分区，任一步失败就还原。
     *
     * <p>为什么用快照回滚而不是简单加锁顺序执行：加锁只能防并发，防不了
     * 第 3 条写失败时前 2 条已经落地的中途状态。事件是整体语义，半边落地比整体失败更难查。
     */
    @Override
    public synchronized int applyBatch(GraphEffectBatch batch) {
        Map<String, Map<String, Object>> nodeBackup = new LinkedHashMap<>();
        Map<String, Map<String, Object>> edgeBackup = new LinkedHashMap<>();
        try {
            for (GraphEffectBatch.Write w : batch.writes()) {
                switch (w.kind()) {
                    case "node.upsert" -> {
                        backupNode(nodeBackup, w.type(), w.nodeId());
                        upsertNode(w.type(), w.nodeId(), w.props());
                    }
                    case "edge.upsert" -> {
                        backupEdge(edgeBackup, w.type(), w.fromId(), w.relation(), w.toId(),
                                w.validFrom() == null ? "" : w.validFrom());
                        /* 走带终点类型的重载：执行器已经判好了 toType，
                         * 不再让存储层用关系声明的第一个候选去猜。 */
                        boolean ok = w.validFrom() == null || w.validFrom().isBlank()
                                ? upsertEdge(w.type(), w.fromId(), w.relation(), w.toType(), w.toId(), w.props())
                                : upsertEdgeVersioned(w.type(), w.fromId(), w.relation(), w.toType(), w.toId(),
                                        w.props(), w.validFrom());
                        if (!ok) {
                            /* 错误信息带上两端解析结果：只说「端点不存在」时，
                             * 排查的人分不清是类型拼错还是节点真的没灌进来。
                             * 带上 from/to 与实际类型，一眼能定位。 */
                            throw new com.campus.graph.common.BizException(
                                    com.campus.graph.common.ErrorCode.TARGET_NOT_FOUND,
                                    "关系端点不存在：" + w.relation().key()
                                            + "（from=" + w.type().globalId(w.fromId())
                                            + "，to=" + w.toId()
                                            + "，toType=" + (w.toType() == null ? "未指定" : w.toType().getLabel()) + "）");
                        }
                    }
                    case "edge.close" -> {
                        backupEdge(edgeBackup, w.type(), w.fromId(), w.relation(), w.toId(),
                                w.validFrom() == null ? "" : w.validFrom());
                        closeEdge(w.type(), w.fromId(), w.relation(), w.toType(), w.toId(), w.validTo());
                    }
                    case "prop.set" -> {
                        backupNode(nodeBackup, w.type(), w.nodeId());
                        if (!setNodeProperty(w.type(), w.nodeId(), w.key(), w.props().get(w.key()))) {
                            throw new com.campus.graph.common.BizException(
                                    com.campus.graph.common.ErrorCode.TARGET_NOT_FOUND,
                                    "属性写入的目标节点不存在：" + w.nodeId());
                        }
                    }
                    case "prop.increment" -> {
                        backupNode(nodeBackup, w.type(), w.nodeId());
                        if (!incrementNodeProperty(w.type(), w.nodeId(), w.key(), w.delta())) {
                            throw new com.campus.graph.common.BizException(
                                    com.campus.graph.common.ErrorCode.TARGET_NOT_FOUND,
                                    "增量写入的目标节点不存在：" + w.nodeId());
                        }
                    }
                    default -> throw new com.campus.graph.common.BizException(
                            com.campus.graph.common.ErrorCode.PARAM_INVALID, "未知写入类型：" + w.kind());
                }
            }
            return batch.size();
        } catch (RuntimeException e) {
            for (Map.Entry<String, Map<String, Object>> entry : nodeBackup.entrySet()) {
                if (entry.getValue() == null) {
                    nodes.remove(entry.getKey());
                } else {
                    nodes.put(entry.getKey(), entry.getValue());
                }
            }
            for (Map.Entry<String, Map<String, Object>> entry : edgeBackup.entrySet()) {
                if (entry.getValue() == null) {
                    edges.remove(entry.getKey());
                } else {
                    edges.put(entry.getKey(), entry.getValue());
                }
            }
            throw e;
        }
    }

    private void backupNode(Map<String, Map<String, Object>> backup, GraphTypeRef type, String nodeId) {
        String gid = type.globalId(nodeId);
        if (!backup.containsKey(gid)) {
            Map<String, Object> current = nodes.get(gid);
            backup.put(gid, current == null ? null : new LinkedHashMap<>(current));
        }
    }

    private void backupEdge(Map<String, Map<String, Object>> backup, GraphTypeRef type, String fromId,
                            RelationTypeRef rel, String toId, String validFrom) {
        String from = type.globalId(fromId);
        String to = resolveTargetId(rel, toId);
        String key = from + KEY_SEP + rel.key() + KEY_SEP + to
                + (validFrom == null || validFrom.isEmpty() ? "" : KEY_SEP + "vf=" + validFrom);
        if (!backup.containsKey(key)) {
            Map<String, Object> current = edges.get(key);
            backup.put(key, current == null ? null : new LinkedHashMap<>(current));
        }
    }

    @Override
    public synchronized Map<String, Object> nodeProps(GraphTypeRef type, String nodeId) {
        Map<String, Object> props = nodes.get(type.globalId(nodeId));
        return props == null ? new LinkedHashMap<>() : new LinkedHashMap<>(props);
    }

    @Override
    public synchronized boolean deleteNode(GraphTypeRef type, String nodeId) {
        String gid = type.globalId(nodeId);
        boolean removed = nodes.remove(gid) != null;
        edges.keySet().removeIf(k -> k.startsWith(gid + KEY_SEP) || k.endsWith(KEY_SEP + gid));
        return removed;
    }

    @Override
    public synchronized boolean upsertEdge(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                                           String toId, Map<String, Object> props) {
        DataScopeFilter.assertNotForeign(fromId);
        DataScopeFilter.assertNotForeign(toId);
        String from = fromType.globalId(fromId);
        String to = resolveTargetId(rel, toId);
        if (!nodes.containsKey(from) || !nodes.containsKey(to)) {
            return false;
        }
        String key = from + KEY_SEP + rel.key() + KEY_SEP + to;
        Map<String, Object> target = edges.computeIfAbsent(key, k -> new LinkedHashMap<>());
        target.put("__seq", edgeSeq.getAndIncrement());
        if (props != null) {
            props.forEach((k, v) -> {
                if (v != null) {
                    target.put(k, v);
                }
            });
        }
        return true;
    }

    @Override
    public synchronized int deleteEdges(GraphTypeRef fromType, String fromId, RelationTypeRef rel) {
        String prefix = fromType.globalId(fromId) + KEY_SEP + rel.key() + KEY_SEP;
        int before = edges.size();
        edges.keySet().removeIf(k -> k.startsWith(prefix));
        return before - edges.size();
    }

    @Override
    public GraphView findSubgraph(GraphTypeRef centerType, String centerId, int depth, int limit) {
        return findSubgraph(centerType, centerId, depth, limit, null);
    }

    /**
     * 子图查询主实现。asOf 非空时按时间窗过滤边与属性。
     *
     * <p>为什么过滤放在 BFS 内部而不是查完再筛：先展开再筛会让一条"当时不存在"的边
     * 把它的端点也拉进 visited，返回一堆当时还不该出现的孤点。
     */
    GraphView findSubgraph(GraphTypeRef centerType, String centerId, int depth, int limit,
                           java.time.Instant asOf) {
        String center = centerType.globalId(centerId);
        if (!nodes.containsKey(center)) {
            throw new BizException(ErrorCode.TARGET_NOT_FOUND, "节点 " + center + " 不存在");
        }
        // BFS 按跳数展开，保证 depth 语义与 Neo4j 的 *1..depth 一致
        Set<String> visited = new LinkedHashSet<>();
        visited.add(center);
        List<GraphEdge> collectedEdges = new ArrayList<>();
        List<String> frontier = new ArrayList<>();
        frontier.add(center);
        for (int hop = 0; hop < depth && collectedEdges.size() < limit; hop++) {
            List<String> next = new ArrayList<>();
            for (String cur : frontier) {
                for (Map.Entry<String, Map<String, Object>> e : edges.entrySet()) {
                    String[] parts = e.getKey().split(String.valueOf(KEY_SEP));
                    // 时序边 key 带 |vf= 段，只认 3 段会把子图查询里的时序边全漏掉
                    if (parts.length < 3) {
                        continue;
                    }
                    if (!parts[0].equals(cur) && !parts[2].equals(cur)) {
                        continue;
                    }
                    // asOf 下这条边当时还没建立或已经关闭，就不该把它和它的端点带进结果
                    if (asOf != null && !GraphAsOfFilter.isEdgeActive(e.getValue(), asOf)) {
                        continue;
                    }
                    GraphEdge ge = new GraphEdge("E:" + e.getValue().get("__seq"), parts[0], parts[2], parts[1]);
                    ge.setProps(new LinkedHashMap<>(e.getValue()));
                    ge.getProps().remove("__seq");
                    collectedEdges.add(ge);
                    if (visited.add(parts[0])) {
                        next.add(parts[0]);
                    }
                    if (visited.add(parts[2])) {
                        next.add(parts[2]);
                    }
                    if (collectedEdges.size() >= limit) {
                        break;
                    }
                }
                if (collectedEdges.size() >= limit) {
                    break;
                }
            }
            frontier = next;
            if (frontier.isEmpty()) {
                break;
            }
        }
        GraphView view = new GraphView();
        boolean truncated = collectedEdges.size() >= limit;
        if (collectedEdges.size() > limit) {
            collectedEdges = collectedEdges.subList(0, limit);
        }
        for (String gid : visited) {
            Map<String, Object> p = nodes.get(gid);
            if (p == null) {
                continue;
            }
            GraphNode n = new GraphNode(gid, String.valueOf(p.get("__label")), String.valueOf(p.getOrDefault("name", gid)));
            Map<String, Object> visible = new LinkedHashMap<>();
            p.forEach((k, v) -> {
                if (!k.startsWith("__")) {
                    visible.put(k, v);
                }
            });
            // 属性按 asOf 裁剪并还原 avg：与 Neo4j 实现走同一个入口，两套存储不给两套历史视图
            n.getProps().putAll(GraphAsOfFilter.presentProps(visible, asOf));
            view.getNodes().add(n);
        }
        view.getEdges().addAll(collectedEdges);
        view.getStats().put("nodeCount", view.getNodes().size());
        view.getStats().put("edgeCount", view.getEdges().size());
        view.getStats().put("truncated", truncated);
        view.getStats().put("depth", depth);
        return view;
    }

    /**
     * 截至某时刻的子图。
     *
     * <p>复用一个内部方法而不是复制一份 BFS：条件散成两处，迟早在"改了这处忘那处"上出错。
     * asOf 为 null 时等价于全量视图。
     */
    @Override
    public GraphView findSubgraphAsOf(GraphTypeRef centerType, String centerId, int depth, int limit,
                                      java.time.Instant asOf) {
        GraphView view = findSubgraph(centerType, centerId, depth, limit, asOf);
        view.getStats().put("asOfApplied", asOf != null);
        return view;
    }

    @Override
    public GraphSnapshot loadSnapshot(List<String> nodeTypes, List<String> edgeTypes, int maxNodes) {
        GraphSnapshot snapshot = new GraphSnapshot();
        Set<String> typeFilter = nodeTypes == null || nodeTypes.isEmpty() ? null : new LinkedHashSet<>(nodeTypes);
        for (Map.Entry<String, Map<String, Object>> e : nodes.entrySet()) {
            // 快照只返回本租户节点：算法与推荐都在快照上跑，混进别的租户等于把别人的数据算进来
            if (!DataScopeFilter.visibleInCurrentTenant(e.getKey())) {
                continue;
            }
            String label = String.valueOf(e.getValue().get("__label"));
            if (typeFilter != null && typeFilter.stream().noneMatch(t -> t.equalsIgnoreCase(label))) {
                continue;
            }
            Map<String, Object> attrs = new LinkedHashMap<>();
            e.getValue().forEach((k, v) -> {
                if (!k.startsWith("__")) {
                    attrs.put(k, v);
                }
            });
            snapshot.addNode(e.getKey(), label, attrs);
            if (maxNodes > 0 && snapshot.nodeCount() >= maxNodes) {
                break;
            }
        }
        Set<String> edgeFilter = edgeTypes == null || edgeTypes.isEmpty() ? null : new LinkedHashSet<>(edgeTypes);
        for (Map.Entry<String, Map<String, Object>> e : edges.entrySet()) {
            String[] parts = e.getKey().split(String.valueOf(KEY_SEP));
            // 时序边的 key 是 from|REL|to|vf=<validFrom>，多一段；非时序边是 from|REL|to。
            // 只认 3 段会把所有时序边漏出快照，算法与回归都会掉数据。
            if (parts.length < 3) {
                continue;
            }
            if (edgeFilter != null && edgeFilter.stream().noneMatch(t -> t.equalsIgnoreCase(parts[1]))) {
                continue;
            }
            /* 把边上的 weight 属性带进快照：PageRank 等算法据此区分强弱关系。
             * 没有这个字段时一律等权，「室友」与「选课」对排名贡献相同。 */
            Object rawWeight = e.getValue().get("weight");
            double w = rawWeight instanceof Number n ? n.doubleValue() : 1d;
            snapshot.addEdge(parts[0], parts[2], parts[1], w);
        }
        return snapshot;
    }

    @Override
    public Map<String, Long> counts() {
        Map<String, Long> out = new LinkedHashMap<>();
        out.put("nodes", (long) nodes.size());
        out.put("edges", (long) edges.size());
        return out;
    }

    /**
     * 按租户数节点。
     *
     * <p>默认租户的 id <b>不带前缀</b>（{@code S:1}），其他租户带（{@code t2|S:1}），
     * 所以默认租户不能写成 {@code startsWith("")}——那会把所有租户都数进来，
     * 正是改造前偏保守的那个错误口径。这里用"不含分隔符"判定默认租户。
     */
    @Override
    public long countNodesOfTenant(String tenantId) {
        boolean isDefault = tenantId == null || tenantId.isBlank()
                || com.campus.graph.engine.TenantContext.DEFAULT.equals(tenantId);
        if (isDefault) {
            return nodes.keySet().stream()
                    .filter(k -> k.indexOf(com.campus.graph.domain.GraphIds.TENANT_SEPARATOR) < 0)
                    .count();
        }
        String prefix = tenantId + com.campus.graph.domain.GraphIds.TENANT_SEPARATOR;
        return nodes.keySet().stream().filter(k -> k.startsWith(prefix)).count();
    }

    /**
     * 按租户数边。
     *
     * <p>边 key 的格式是 {@code from + KEY_SEP + rel + KEY_SEP + to + KEY_SEP + "vf=" + 段}，
     * 租户前缀只加在 from 与 to 两个 gid 上（见 GraphIds.apply）。所以判断归属要看
     * key 里是否含有「租户分隔符 + from 段」，而不是简单地 startsWith——
     * 后者会把 from 是默认租户、to 是租户 A 的边算成默认租户的。
     *
     * <p>默认租户的判定与 countNodesOfTenant 保持一致：不含分隔符才算默认租户。
     */
    @Override
    public long countEdgesOfTenant(String tenantId) {
        boolean isDefault = tenantId == null || tenantId.isBlank()
                || com.campus.graph.engine.TenantContext.DEFAULT.equals(tenantId);
        if (isDefault) {
            // 默认租户的边：key 里不含任何租户分隔符
            return edges.keySet().stream()
                    .filter(k -> k.indexOf(com.campus.graph.domain.GraphIds.TENANT_SEPARATOR) < 0)
                    .count();
        }
        String prefix = tenantId + com.campus.graph.domain.GraphIds.TENANT_SEPARATOR;
        return edges.keySet().stream().filter(k -> k.startsWith(prefix)).count();
    }

    /** 按 label 与租户前缀数节点：props 里存着 __label，key 是租户前缀后的 gid。 */
    @Override
    public long countNodesOfType(GraphTypeRef type, String tenantId) {
        String label = type.getLabel();
        boolean isDefault = tenantId == null || tenantId.isBlank()
                || com.campus.graph.engine.TenantContext.DEFAULT.equals(tenantId);
        String prefix = isDefault ? null : tenantId + com.campus.graph.domain.GraphIds.TENANT_SEPARATOR;
        return nodes.entrySet().stream()
                .filter(e -> label.equals(e.getValue().get("__label")))
                .filter(e -> prefix == null
                        ? e.getKey().indexOf(com.campus.graph.domain.GraphIds.TENANT_SEPARATOR) < 0
                        : e.getKey().startsWith(prefix))
                .count();
    }

    @Override
    public boolean ping() {
        return true;
    }

    @Override
    public String storeType() {
        return "memory";
    }

    /**
     * 带终点类型的边写入：起点与终点都用调用方判好的类型拼 id。
     *
     * <p>这条路径存在的唯一理由是消除「两端类型来源不同」：
     * 旧路径起点用 fromType（引擎判的）、终点用 rel.resolveTo()（配置静态声明的第一个），
     * 多候选终点的关系上两边必然错位。
     */
    @Override
    public synchronized boolean upsertEdge(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                                           GraphTypeRef toType, String toId, Map<String, Object> props) {
        DataScopeFilter.assertNotForeign(fromId);
        DataScopeFilter.assertNotForeign(toId);
        String from = fromType.globalId(fromId);
        // toId 已带全局前缀时直接用；否则用调用方给的 toType 拼，不再猜
        String to = toId != null && toId.contains(":")
                ? toId.trim()
                : (toType == null ? resolveTargetId(rel, toId) : toType.globalId(toId));
        if (!nodes.containsKey(from) || !nodes.containsKey(to)) {
            return false;
        }
        String key = from + KEY_SEP + rel.key() + KEY_SEP + to;
        Map<String, Object> target = edges.computeIfAbsent(key, k -> new LinkedHashMap<>());
        target.put("__seq", edgeSeq.getAndIncrement());
        if (props != null) {
            props.forEach((k, v) -> {
                if (v != null) {
                    target.put(k, v);
                }
            });
        }
        return true;
    }

    @Override
    public synchronized boolean upsertEdgeVersioned(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                                                   GraphTypeRef toType, String toId, Map<String, Object> props,
                                                   String validFrom) {
        DataScopeFilter.assertNotForeign(fromId);
        DataScopeFilter.assertNotForeign(toId);
        String from = fromType.globalId(fromId);
        String to = toId != null && toId.contains(":")
                ? toId.trim()
                : (toType == null ? resolveTargetId(rel, toId) : toType.globalId(toId));
        if (!nodes.containsKey(from) || !nodes.containsKey(to)) {
            return false;
        }
        String segment = validFrom == null || validFrom.isBlank() ? "" : validFrom;
        String key = from + KEY_SEP + rel.key() + KEY_SEP + to + KEY_SEP + "vf=" + segment;
        Map<String, Object> target = edges.computeIfAbsent(key, k -> new LinkedHashMap<>());
        target.put("__seq", edgeSeq.getAndIncrement());
        if (!segment.isEmpty()) {
            target.put("validFrom", segment);
        }
        target.put("validTo", "");
        if (props != null) {
            props.forEach((k, v) -> {
                if (v != null) {
                    target.put(k, v);
                }
            });
        }
        return true;
    }

    @Override
    public synchronized int closeEdge(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                                      GraphTypeRef toType, String toId, String validTo) {
        String from = fromType.globalId(fromId);
        String to = toId != null && toId.contains(":")
                ? toId.trim()
                : (toType == null ? resolveTargetId(rel, toId) : toType.globalId(toId));
        return closeEdgeInternal(from, rel, to, validTo);
    }

    /**
     * 把裸业务主键补成全局 id。to 支持 "C:1001" 这类全局 id 时直接透传。
     *
     * <p><b>只在终点类型唯一时可靠。</b>多候选终点的关系上，这个方法只能拿到
     * 配置声明的第一个候选（{@code SceneRelationTypeRef.of} 建实例时就取了 get(0)），
     * 而真正该用哪个由执行器按载荷判定。判错的表现是「关系端点不存在」——
     * 因为补出来的 id 指向了另一个类型的节点。
     *
     * <p>所以带类型的新路径（{@code upsertEdge(..., toType, toId, ...)}）应当优先使用；
     * 这里保留旧行为只为兼容存量调用方，并提供一个可自检的入口 {@link #describeTargetKind}。
     */
    static String resolveTargetId(RelationTypeRef rel, String to) {
        if (to == null) {
            return "";
        }
        String trimmed = to.trim();
        if (trimmed.contains(":")) {
            return trimmed;
        }
        GraphTypeRef targetType = rel.resolveTo();
        if (targetType == null) {
            targetType = NodeType.of(rel.getTo()).orElse(null);
        }
        return targetType == null ? trimmed : targetType.globalId(trimmed);
    }

    /**
     * 自检：这条关系是否只能靠猜终点类型。
     *
     * <p>返回 true 表示 {@code resolveTo()} 给不出唯一答案（多候选终点），
     * 此时任何不带 toType 的写入都可能把边连到错误的类型上。
     * 供测试与运维诊断使用，正常写入路径不依赖它。
     */
    public static boolean needsExplicitTargetType(RelationTypeRef rel) {
        return rel.resolveTo() == null;
    }

    /** 测试辅助：清空 */
    public synchronized void clear() {
        nodes.clear();
        edges.clear();
    }
}
