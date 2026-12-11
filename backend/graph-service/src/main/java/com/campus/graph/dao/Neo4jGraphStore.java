package com.campus.graph.dao;

import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.DataScopeFilter;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.domain.GraphEffectBatch;
import com.campus.graph.domain.GraphAsOfFilter;
import com.campus.graph.domain.GraphEdge;
import com.campus.graph.domain.GraphNode;
import com.campus.graph.domain.GraphView;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RelationType;
import com.campus.graph.domain.RelationTypeRef;
import com.campus.graph.domain.SceneTypeRef;
import jakarta.annotation.PreDestroy;
import org.neo4j.driver.AccessMode;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Config;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Record;
import org.neo4j.driver.Result;
import org.neo4j.driver.Session;
import org.neo4j.driver.SessionConfig;
import org.neo4j.driver.TransactionCallback;
import org.neo4j.driver.Value;
import org.neo4j.driver.types.Node;
import org.neo4j.driver.types.Relationship;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Neo4j 图存储实现 —— <b>graph-service 是 Neo4j 的唯一写者</b>（项目负责人确认 Q-D1 / 架构 ADR-07）。
 *
 * <p>安全与性能约束的落地方式：
 * <ul>
 *   <li>节点/关系标签一律来自 {@link NodeType} / {@link RelationType} 白名单枚举，
 *       绝不把外部字符串拼进 Cypher，从根上消除注入；</li>
 *   <li>所有写入走参数化 {@code MERGE ... SET n += $props}；</li>
 *   <li>每个节点冗余一个 {@code gid} 属性（形如 {@code S:20210001}），
 *       既让 G6 直接消费，也让跨类型查询不必按 label 分别取业务主键；</li>
 *   <li>子图查询 depth 只允许 1-2、limit ≤500（ADR-01），并带驱动级超时。</li>
 * </ul>
 */
@Repository
@ConditionalOnProperty(name = "graph.store", havingValue = "neo4j", matchIfMissing = true)
public class Neo4jGraphStore implements GraphStore {


    private static final Logger log = LoggerFactory.getLogger(Neo4jGraphStore.class);

    /** 全局 id 冗余属性名，与内存实现保持一致 */
    public static final String GID = "gid";

    /**
     * 场景 → 驱动的路由。
     *
     * <p>改造前这里是单个 {@code Driver}，三场景共用一个库、靠查询条件隔离。
     * 现在每场景一个实例，{@code driver()} 按请求场景返回对应驱动——
     * 校园的查询连的是校园的库，物理上读不到企业/医院的节点。
     *
     * <p>未配置分场景实例时路由内部只有主实例，行为与改造前完全一致。
     */
    private final SceneGraphRouter router;
    private final GraphProperties props;
    /** 类型目录：为空时按枚举目录处理，见 {@link #catalog()} */
    private GraphTypeCatalog catalog;
    /** 装配进来的场景对象；存在时每次查表都向它要最新目录，保证切换后不会读到旧标签 */
    private com.campus.graph.engine.GraphSceneTypes sceneTypes;
    private final SessionConfig sessionConfig;

    public Neo4jGraphStore(GraphProperties props) {
        this.props = props;
        this.router = new SceneGraphRouter(props);
        this.sessionConfig = SessionConfig.builder().withDefaultAccessMode(AccessMode.WRITE).build();
        log.info("Neo4j 图存储已初始化，graph-service 为唯一写者（ADR-07）");
    }

    /** 当前请求所属场景的驱动。 */
    private Driver driver() {
        return router.driver();
    }

    /** 供跨场景查询取全部场景的驱动。 */
    public SceneGraphRouter router() {
        return router;
    }

    @PreDestroy
    public void close() {
        router.close();
    }

    @Override
    public boolean upsertNode(GraphTypeRef type, String nodeId, Map<String, Object> props) {
        DataScopeFilter.assertNotForeign(nodeId);
        // 合并键用 gid 而不是业务主键：业务主键只在租户内唯一，不同租户的同一业务 id
        // 必须落成两个节点。业务主键仍写回属性，外部按它查节点的行为不变。
        String cypher = "MERGE (n:" + type.getLabel() + " {" + GID + ": $gid}) "
                + "SET n += $props, n." + type.keyProperty() + " = $id, n." + GID + " = $gid "
                + "RETURN n." + GID + " AS gid";
        Map<String, Object> params = new HashMap<>();
        params.put("id", type.globalId(rawId(nodeId)));
        params.put("gid", type.globalId(rawId(nodeId)));
        params.put("props", sanitize(props));
        try (Session s = driver().session(sessionConfig)) {
            return s.executeWrite((TransactionCallback<Boolean>) tx -> tx.run(cypher, params).hasNext());
        } catch (Exception e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    /**
     * 时序边写入（设计 §2.4 方案 B）。
     *
     * <p>先查该配对下未关闭的边：有就补 validFrom 并更新属性，没有才新建一段。
     * 这样存量 campus 边（没有 validFrom 属性）会被自动归位，不需要停写迁移窗口。
     * 代价是每次时序写多一次索引读，换的是"老数据不用停服补字段"。
     */
    @Override
    public boolean upsertEdgeVersioned(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                                        String toId, Map<String, Object> props, String validFrom) {
        GraphTypeRef toType = resolveToType(rel);
        if (!rel.allows(fromType, toType)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "关系 " + rel.key() + " 两端类型不匹配：" + fromType.getLabel() + " -> " + toType.getLabel());
        }
        DataScopeFilter.assertNotForeign(fromId);
        DataScopeFilter.assertNotForeign(toId);
        Map<String, Object> merged = new LinkedHashMap<>(sanitize(props));
        if (validFrom != null && !validFrom.isBlank()) {
            merged.put("validFrom", validFrom);
        }
        merged.put("validTo", "");
        String find = "MATCH (a:" + fromType.getLabel() + " {" + GID + ": $fid})"
                + "-[r:" + rel.key() + "]->(b:" + toType.getLabel() + " {" + GID + ": $tid}) "
                + "WHERE r.validTo IS NULL OR r.validTo = '' "
                + "WITH r ORDER BY coalesce(r.validFrom, '') DESC LIMIT 1 "
                + "SET r += $props RETURN count(r) AS c";
        Map<String, Object> params = new HashMap<>();
        params.put("fid", fromType.globalId(rawId(fromId)));
        params.put("tid", toType.globalId(rawId(toId)));
        params.put("props", merged);
        try (Session s = driver().session(sessionConfig)) {
            // 只执行一次：先 hasNext 再 next 会把同一条语句跑两遍
            Long updated = s.executeWrite((TransactionCallback<Long>) tx -> {
                Result r = tx.run(find, params);
                return r.hasNext() ? r.next().get("c").asLong() : 0L;
            });
            if (updated != null && updated > 0) {
                return true;
            }
        } catch (org.neo4j.driver.exceptions.Neo4jException e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
        // 没有未关闭段（或首次进入）：新建一段，validFrom 参与合并键
        String create = "MATCH (a:" + fromType.getLabel() + " {" + GID + ": $fid}) "
                + "MATCH (b:" + toType.getLabel() + " {" + GID + ": $tid}) "
                + "MERGE (a)-[r:" + rel.key() + " {validFrom: $vf}]->(b) "
                + "SET r += $props RETURN count(r) AS c";
        params.put("vf", validFrom == null ? "" : validFrom);
        try (Session s = driver().session(sessionConfig)) {
            return s.executeWrite((TransactionCallback<Boolean>) tx -> {
                Result r = tx.run(create, params);
                return r.hasNext() && r.next().get("c").asLong() > 0;
            });
        } catch (org.neo4j.driver.exceptions.Neo4jException e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    /** 关闭最近一段未关闭边。多条并存时取 validFrom 最大的一条，避免关掉正在生效的新段。 */
    @Override
    public int closeEdge(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                          String toId, String validTo) {
        GraphTypeRef toType = resolveToType(rel);
        String cypher = "MATCH (a:" + fromType.getLabel() + " {" + GID + ": $fid})"
                + "-[r:" + rel.key() + "]->(b:" + toType.getLabel() + " {" + GID + ": $tid}) "
                + "WHERE r.validTo IS NULL OR r.validTo = '' "
                + "WITH r ORDER BY coalesce(r.validFrom, '') DESC LIMIT 1 "
                + "SET r.validTo = $vt RETURN count(r) AS c";
        Map<String, Object> params = new HashMap<>();
        params.put("fid", fromType.globalId(rawId(fromId)));
        params.put("tid", toType.globalId(rawId(toId)));
        params.put("vt", validTo == null ? "" : validTo);
        try (Session s = driver().session(sessionConfig)) {
            return s.executeWrite((TransactionCallback<Integer>) tx -> {
                Result r = tx.run(cypher, params);
                return r.hasNext() ? r.next().get("c").asInt() : 0;
            });
        } catch (org.neo4j.driver.exceptions.Neo4jException e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    /**
     * 写单个节点属性。
     *
     * <p>key 来自配置，不能拼进 Cypher：这里用 {@code SET n += $props} 传一个单键 Map，
     * 属性名走参数化，配置里写什么就落什么，不构成注入。
     */
    @Override
    public boolean setNodeProperty(GraphTypeRef type, String nodeId, String key, Object value) {
        String cypher = "MATCH (n:" + type.getLabel() + " {" + GID + ": $id}) "
                + "SET n += $props RETURN count(n) AS c";
        Map<String, Object> params = new HashMap<>();
        params.put("id", type.globalId(rawId(nodeId)));
        params.put("props", Map.of(key, value));
        try (Session s = driver().session(sessionConfig)) {
            return s.executeWrite((TransactionCallback<Boolean>) tx -> {
                Result r = tx.run(cypher, params);
                return r.hasNext() && r.next().get("c").asLong() > 0;
            });
        } catch (org.neo4j.driver.exceptions.Neo4jException e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    /** 数值增量。用动态属性名 {@code n[$key]} 传参，避免配置里的 key 拼进语句。 */
    @Override
    public boolean incrementNodeProperty(GraphTypeRef type, String nodeId, String key, double delta) {
        String cypher = "MATCH (n:" + type.getLabel() + " {" + GID + ": $id}) "
                + "SET n[$key] = coalesce(n[$key], 0) + $delta RETURN count(n) AS c";
        Map<String, Object> params = new HashMap<>();
        params.put("id", type.globalId(rawId(nodeId)));
        params.put("key", key);
        params.put("delta", delta);
        try (Session s = driver().session(sessionConfig)) {
            return s.executeWrite((TransactionCallback<Boolean>) tx -> {
                Result r = tx.run(cypher, params);
                return r.hasNext() && r.next().get("c").asLong() > 0;
            });
        } catch (org.neo4j.driver.exceptions.Neo4jException e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    /**
     * 原子应用一批写入（一条事件一个事务）。
     *
     * <p>为什么放在一个 {@code executeWrite} 里而不是逐条提交：attribute.delta 不幂等，
     * 中途失败留半套数据，重放时会把已提交部分再做一遍。整批失败时由驱动回滚。
     */
    @Override
    public int applyBatch(GraphEffectBatch batch) {
        try (Session s = driver().session(sessionConfig)) {
            return s.executeWrite((TransactionCallback<Integer>) tx -> {
                int applied = 0;
                for (GraphEffectBatch.Write w : batch.writes()) {
                    switch (w.kind()) {
                        case "node.upsert" -> {
                            applyNode(tx, w);
                            applied++;
                        }
                        case "edge.upsert" -> {
                            applyEdge(tx, w);
                            applied++;
                        }
                        case "edge.close" -> {
                            applyClose(tx, w);
                            applied++;
                        }
                        case "prop.set" -> {
                            applySet(tx, w);
                            applied++;
                        }
                        case "prop.increment" -> {
                            applyIncrement(tx, w);
                            applied++;
                        }
                        default -> throw new BizException(ErrorCode.PARAM_INVALID,
                                "未知写入类型：" + w.kind());
                    }
                }
                return applied;
            });
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    /** 分批语句与单条方法共用同一套 Cypher，区别只是跑在调用方给的事务里。 */
    private void applyNode(org.neo4j.driver.TransactionContext tx, GraphEffectBatch.Write w) {
        String cypher = "MERGE (n:" + w.type().getLabel() + " {" + GID + ": $gid}) "
                + "SET n += $props, n." + w.type().keyProperty() + " = $id, n." + GID + " = $gid "
                + "RETURN count(n) AS c";
        Map<String, Object> params = new HashMap<>();
        params.put("id", w.type().globalId(rawId(w.nodeId())));
        params.put("gid", w.type().globalId(rawId(w.nodeId())));
        params.put("props", sanitize(w.props()));
        tx.run(cypher, params).consume();
    }

    private void applyEdge(org.neo4j.driver.TransactionContext tx, GraphEffectBatch.Write w) {
        GraphTypeRef toType = resolveToType(w.relation());
        if (!w.relation().allows(w.type(), toType)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "关系 " + w.relation().key() + " 两端类型不匹配：" + w.type().getLabel()
                            + " -> " + toType.getLabel());
        }
        String validFrom = w.validFrom() == null ? "" : w.validFrom();
        // 先查未关闭段（设计 §2.4 方案 B）：存量边没有 validFrom，直接 MERGE 会产生重复边
        String find = "MATCH (a:" + w.type().getLabel() + " {" + GID + ": $fid})"
                + "-[r:" + w.relation().key() + "]->(b:" + toType.getLabel() + " {" + GID + ": $tid}) "
                + "WHERE r.validTo IS NULL OR r.validTo = '' "
                + "WITH r ORDER BY coalesce(r.validFrom, '') DESC LIMIT 1 "
                + "SET r += $props RETURN count(r) AS c";
        Map<String, Object> params = new HashMap<>();
        params.put("fid", w.type().globalId(rawId(w.fromId())));
        params.put("tid", toType.globalId(rawId(w.toId())));
        Map<String, Object> merged = new LinkedHashMap<>(sanitize(w.props()));
        merged.put("validTo", "");
        if (!validFrom.isEmpty()) {
            merged.put("validFrom", validFrom);
        }
        params.put("props", merged);
        Result found = tx.run(find, params);
        long updated = found.hasNext() ? found.next().get("c").asLong() : 0L;
        if (updated > 0) {
            return;
        }
        String create = "MATCH (a:" + w.type().getLabel() + " {" + GID + ": $fid}) "
                + "MATCH (b:" + toType.getLabel() + " {" + GID + ": $tid}) "
                + "MERGE (a)-[r:" + w.relation().key() + " {validFrom: $vf}]->(b) "
                + "SET r += $props RETURN count(r) AS c";
        params.put("vf", validFrom);
        Result created = tx.run(create, params);
        long wrote = created.hasNext() ? created.next().get("c").asLong() : 0L;
        if (wrote == 0) {
            throw new BizException(ErrorCode.TARGET_NOT_FOUND,
                    "关系端点不存在：" + w.relation().key() + " " + w.fromId() + "->" + w.toId());
        }
    }

    private void applyClose(org.neo4j.driver.TransactionContext tx, GraphEffectBatch.Write w) {
        GraphTypeRef toType = resolveToType(w.relation());
        String cypher = "MATCH (a:" + w.type().getLabel() + " {" + GID + ": $fid})"
                + "-[r:" + w.relation().key() + "]->(b:" + toType.getLabel() + " {" + GID + ": $tid}) "
                + "WHERE r.validTo IS NULL OR r.validTo = '' "
                + "WITH r ORDER BY coalesce(r.validFrom, '') DESC LIMIT 1 "
                + "SET r.validTo = $vt RETURN count(r) AS c";
        Map<String, Object> params = new HashMap<>();
        params.put("fid", w.type().globalId(rawId(w.fromId())));
        params.put("tid", toType.globalId(rawId(w.toId())));
        params.put("vt", w.validTo() == null ? "" : w.validTo());
        tx.run(cypher, params).consume();
    }

    private void applySet(org.neo4j.driver.TransactionContext tx, GraphEffectBatch.Write w) {
        String cypher = "MATCH (n:" + w.type().getLabel() + " {" + GID + ": $id}) "
                + "SET n += $props RETURN count(n) AS c";
        Map<String, Object> params = new HashMap<>();
        params.put("id", w.type().globalId(rawId(w.nodeId())));
        params.put("props", Map.of(w.key(), w.props().get(w.key())));
        Result r = tx.run(cypher, params);
        if (!r.hasNext() || r.next().get("c").asLong() == 0) {
            throw new BizException(ErrorCode.TARGET_NOT_FOUND, "属性写入的目标节点不存在：" + w.nodeId());
        }
    }

    private void applyIncrement(org.neo4j.driver.TransactionContext tx, GraphEffectBatch.Write w) {
        String cypher = "MATCH (n:" + w.type().getLabel() + " {" + GID + ": $id}) "
                + "SET n[$key] = coalesce(n[$key], 0) + $delta RETURN count(n) AS c";
        Map<String, Object> params = new HashMap<>();
        params.put("id", w.type().globalId(rawId(w.nodeId())));
        params.put("key", w.key());
        params.put("delta", w.delta());
        Result r = tx.run(cypher, params);
        if (!r.hasNext() || r.next().get("c").asLong() == 0) {
            throw new BizException(ErrorCode.TARGET_NOT_FOUND, "增量写入的目标节点不存在：" + w.nodeId());
        }
    }

    @Override
    public boolean nodeExists(GraphTypeRef type, String nodeId) {
        String cypher = "MATCH (n:" + type.getLabel() + " {" + GID + ": $id}) RETURN count(n) AS c";
        try (Session s = driver().session(sessionConfig)) {
            return s.executeRead((TransactionCallback<Boolean>) tx -> {
                Result r = tx.run(cypher, Map.of("id", type.globalId(rawId(nodeId))));
                return r.hasNext() && r.next().get("c").asLong() > 0;
            });
        } catch (org.neo4j.driver.exceptions.Neo4jException e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    /** 关系终点类型：配置驱动场景用 resolveTo，枚举场景回退按标签查。 */
    private GraphTypeRef resolveToType(RelationTypeRef rel) {
        GraphTypeRef toType = rel.resolveTo();
        if (toType == null) {
            toType = catalog().byLabel(rel.getTo()).orElse(null);
        }
        if (toType == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "关系 " + rel.key() + " 的终点类型未知：" + rel.getTo());
        }
        return toType;
    }

    @Override
    public Map<String, Object> nodeProps(GraphTypeRef type, String nodeId) {
        String cypher = "MATCH (n:" + type.getLabel() + " {" + GID + ": $id}) RETURN n AS node";
        Map<String, Object> params = Map.of("id", type.globalId(rawId(nodeId)));
        try (Session s = driver().session(sessionConfig)) {
            return s.executeRead((TransactionCallback<Map<String, Object>>) tx -> {
                Result r = tx.run(cypher, params);
                Map<String, Object> out = new LinkedHashMap<>();
                if (r.hasNext()) {
                    r.next().get("node").asNode().asMap().forEach((k, v) -> {
                        if (!GID.equals(k)) {
                            out.put(k, v);
                        }
                    });
                }
                return out;
            });
        } catch (org.neo4j.driver.exceptions.Neo4jException e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    @Override
    public boolean deleteNode(GraphTypeRef type, String nodeId) {
        String cypher = "MATCH (n:" + type.getLabel() + " {" + GID + ": $id}) "
                + "DETACH DELETE n RETURN count(*) AS c";
        try (Session s = driver().session(sessionConfig)) {
            return s.executeWrite((TransactionCallback<Boolean>) tx ->
                    tx.run(cypher, Map.of("id", type.globalId(rawId(nodeId)))).hasNext());
        } catch (Exception e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    @Override
    public boolean upsertEdge(GraphTypeRef fromType, String fromId, RelationTypeRef rel,
                              String toId, Map<String, Object> props) {
        GraphTypeRef toType = rel.resolveTo();
        if (toType == null) {
            toType = NodeType.of(rel.getTo()).orElse(null);
        }
        if (toType == null || !rel.allows(fromType, toType)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "关系 " + rel.key() + " 两端类型不匹配：" + fromType.getLabel()
                            + " -> " + (toType == null ? rel.getTo() : toType.getLabel()));
        }
        String cypher = "MATCH (a:" + fromType.getLabel() + " {" + GID + ": $fid}) "
                + "MATCH (b:" + toType.getLabel() + " {" + GID + ": $tid}) "
                + "MERGE (a)-[r:" + rel.key() + "]->(b) "
                + "SET r += $props "
                + "RETURN count(r) AS c";
        Map<String, Object> params = new HashMap<>();
        params.put("fid", fromType.globalId(rawId(fromId)));
        params.put("tid", toType.globalId(rawId(toId)));
        params.put("props", sanitize(props));
        try (Session s = driver().session(sessionConfig)) {
            return s.executeWrite((TransactionCallback<Boolean>) tx -> {
                Result r = tx.run(cypher, params);
                return r.hasNext() && r.next().get("c").asLong() > 0;
            });
        } catch (Exception e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    @Override
    public int deleteEdges(GraphTypeRef fromType, String fromId, RelationTypeRef rel) {
        String cypher = "MATCH (a:" + fromType.getLabel() + " {" + GID + ": $fid})-[r:"
                + rel.key() + "]->() WITH r, count(*) AS ignored DELETE r RETURN count(*) AS c";
        try (Session s = driver().session(sessionConfig)) {
            return s.executeWrite((TransactionCallback<Integer>) tx -> {
                Result r = tx.run(cypher, Map.of("fid", fromType.globalId(rawId(fromId))));
                return r.hasNext() ? r.next().get("c").asInt() : 0;
            });
        } catch (Exception e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    /**
     * 子图查询：depth 只拼接 1 或 2（上层已校验，这里再 clamp 一次），limit 走参数。
     *
     * <p>返回的是"路径集合"，Java 端先建立 elementId → gid 映射再解析关系两端，
     * 因此关系方向与端点类型都准确，不依赖标签猜测。
     */
    @Override
    public GraphView findSubgraph(GraphTypeRef centerType, String centerId, int depth, int limit) {
        int safeDepth = Math.max(1, Math.min(props.getQuery().getMaxDepth(), depth));
        int safeLimit = Math.max(1, Math.min(props.getQuery().getMaxLimit(), limit));
        /* 不在 Cypher 里写 LIMIT：Neo4j 的 LIMIT 作用在「路径数」上，
         * 而 InMemoryGraphStore 的 limit 限制的是「边数」（collectedEdges.size() < limit）。
         * 同一个 limit 值，两条实现返回的子图规模不同——lite 档与 full 档会给出不一样的结果，
         * 这是真实的口径不一致。改为在 readPaths 里按边数截断，两边语义对齐。 */
        String cypher = "MATCH (c:" + centerType.getLabel() + " {" + GID + ": $id}) "
                + "MATCH p = (c)-[*1.." + safeDepth + "]-(n) "
                + "RETURN c AS center, collect(p) AS paths";
        Map<String, Object> params = new HashMap<>();
        params.put("id", centerType.globalId(rawId(centerId)));
        try (Session s = driver().session(sessionConfig)) {
            return s.executeRead((TransactionCallback<GraphView>) tx ->
                    readPaths(tx, cypher, params, safeDepth, null, safeLimit));
        } catch (org.neo4j.driver.exceptions.Neo4jException e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    /**
     * 截至某时刻的子图。
     *
     * <p>时间窗过滤写成路径谓词 {@code all(r IN relationships(p) WHERE ...)}：
     * 先展开路径再在 Java 侧筛，会把"当时不存在"的边一起带出来，端点也会跟着混进节点集。
     * 谓词写在 Cypher 里，Neo4j 能在展开时就剪掉不符合的路径。
     *
     * <p>validTo 用严格大于：边在关闭那一刻已失效，写成 &gt;= 会让当天关闭的边
     * 在关闭时刻的查询里仍然出现。
     */
    @Override
    public GraphView findSubgraphAsOf(GraphTypeRef centerType, String centerId, int depth, int limit,
                                      java.time.Instant asOf) {
        if (asOf == null) {
            GraphView view = findSubgraph(centerType, centerId, depth, limit);
            view.getStats().put("asOfApplied", false);
            return view;
        }
        int safeDepth = Math.max(1, Math.min(props.getQuery().getMaxDepth(), depth));
        int safeLimit = Math.max(1, Math.min(props.getQuery().getMaxLimit(), limit));
        String asOfText = GraphAsOfFilter.format(asOf);
        String cypher = "MATCH (c:" + centerType.getLabel() + " {" + GID + ": $id}) "
                + "MATCH p = (c)-[*1.." + safeDepth + "]-(n) "
                + "WHERE all(r IN relationships(p) WHERE "
                + "(r.validFrom IS NULL OR r.validFrom = '' OR r.validFrom <= $asOf) AND "
                + "(r.validTo IS NULL OR r.validTo = '' OR r.validTo > $asOf)) "
                + "RETURN c AS center, collect(p) AS paths";
        Map<String, Object> params = new HashMap<>();
        params.put("id", centerType.globalId(rawId(centerId)));
        params.put("asOf", asOfText);
        try (Session s = driver().session(sessionConfig)) {
            GraphView view = s.executeRead((TransactionCallback<GraphView>) tx ->
                    readPaths(tx, cypher, params, safeDepth, asOf, safeLimit));
            view.getStats().put("asOfApplied", true);
            view.getStats().put("asOf", asOfText);
            return view;
        } catch (org.neo4j.driver.exceptions.Neo4jException e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
    }

    /**
     * 路径集合解析成 GraphView。全量与 asOf 两条查询共用，避免两处解析逻辑分叉。
     *
     * @param asOf 属性裁剪时刻；null 表示不裁剪（全量查询，改造前行为不变）
     */
    private GraphView readPaths(org.neo4j.driver.TransactionContext tx, String cypher,
                                Map<String, Object> params, int safeDepth, java.time.Instant asOf,
                                int edgeLimit) {
        Result result = tx.run(cypher, params);
        GraphView view = new GraphView();
        Map<String, GraphNode> nodeMap = new LinkedHashMap<>();
        Map<String, String> eidToGid = new HashMap<>();
        Map<String, GraphEdge> edgeMap = new LinkedHashMap<>();
        boolean truncated = false;
        if (result.hasNext()) {
            Record rec = result.next();
            for (Value pv : rec.get("paths").values()) {
                /* 按边数截断，与 InMemoryGraphStore 的 collectedEdges.size() < limit 对齐。
                 * 到量后立刻停：继续解析只会让 edgeMap 超限，最后还得再裁一次。 */
                if (edgeMap.size() >= edgeLimit) {
                    truncated = true;
                    break;
                }
                org.neo4j.driver.types.Path path = pv.asPath();
                for (Node node : path.nodes()) {
                    registerNode(nodeMap, eidToGid, node, asOf);
                }
                for (Relationship rel : path.relationships()) {
                    if (edgeMap.size() >= edgeLimit) {
                        truncated = true;
                        break;
                    }
                    registerEdge(edgeMap, eidToGid, rel);
                }
            }
            if (nodeMap.size() > props.getQuery().getMaxNodes()) {
                truncated = true;
            }
        }
        view.getNodes().addAll(nodeMap.values());
        view.getEdges().addAll(edgeMap.values());
        view.getStats().put("nodeCount", view.getNodes().size());
        view.getStats().put("edgeCount", view.getEdges().size());
        view.getStats().put("truncated", truncated);
        view.getStats().put("depth", safeDepth);
        return view;
    }

    @Override
    public GraphSnapshot loadSnapshot(List<String> nodeTypes, List<String> edgeTypes, int maxNodes) {
        GraphSnapshot snapshot = new GraphSnapshot();
        GraphTypeCatalog cat = catalog();
        Set<String> wantedNodes = new LinkedHashSet<>();
        if (nodeTypes == null || nodeTypes.isEmpty()) {
            wantedNodes.addAll(cat.labels());
        } else {
            for (String t : nodeTypes) {
                wantedNodes.add(cat.byLabel(t).map(GraphTypeRef::getLabel).orElse(t));
            }
        }
        Set<String> wantedEdges = new LinkedHashSet<>();
        if (edgeTypes == null || edgeTypes.isEmpty()) {
            wantedEdges.addAll(cat.relationKeys());
        } else {
            wantedEdges.addAll(edgeTypes);
        }
        int limit = maxNodes > 0 ? maxNodes : 200000;
        try (Session s = driver().session(SessionConfig.builder().withDefaultAccessMode(AccessMode.READ).build())) {
            /* 遍历「请求的标签」而不是 catalog 的类型表。
             *
             * 三场景图共存后，catalog() 只含当前激活场景的类型：
             * 员工/医护节点（Employee/Patient）不在里面，即使调用方显式要它们，
             * 这个循环也永远走不到——目录服务因此只统计到 992/1792，
             * 大屏「部门分布」查不到计数整块为空。
             *
             * 请求里出现 catalog 之外的标签时，用标签自身构造一个类型引用参与查询；
             * 查询只按 label MATCH、gid 从节点属性直接取，不需要真实 idPrefix。 */
            java.util.List<GraphTypeRef> typesToScan = new ArrayList<>();
            for (GraphTypeRef t : cat.types()) {
                if (wantedNodes.contains(t.getLabel())) {
                    typesToScan.add(t);
                }
            }
            for (String wanted : wantedNodes) {
                boolean known = typesToScan.stream()
                        .anyMatch(t -> t.getLabel().equalsIgnoreCase(wanted));
                if (!known) {
                    typesToScan.add(new SceneTypeRef(wanted, wanted, "", List.of()));
                }
            }
            for (GraphTypeRef type : typesToScan) {
                // 快照只取本租户节点：算法与推荐都在快照上跑，混进别的租户就是把别人的数据算进来。
                // 默认租户的 id 不带前缀，所以条件要取反——"不含分隔符"，而不是"前缀为空"
                // （STARTS WITH '' 会匹配全表）。
                String tenantWhere = DataScopeFilter.isDefaultTenant()
                        ? "WHERE NOT n." + GID + " CONTAINS $tenantSep "
                        : "WHERE n." + GID + " STARTS WITH $tenantPrefix ";
                String cypher = "MATCH (n:" + type.getLabel() + ") " + tenantWhere
                        + "RETURN n AS node LIMIT $limit";
                s.executeRead((TransactionCallback<Void>) tx -> {
                    Result r = tx.run(cypher, Map.of("limit", limit,
                            "tenantPrefix", DataScopeFilter.tenantPrefix(),
                            "tenantSep", String.valueOf(com.campus.graph.domain.GraphIds.TENANT_SEPARATOR)));
                    while (r.hasNext()) {
                        Node node = r.next().get("node").asNode();
                        if (!node.containsKey(GID)) {
                            continue;
                        }
                        Map<String, Object> attrs = new LinkedHashMap<>();
                        node.asMap().forEach((k, v) -> {
                            if (!GID.equals(k)) {
                                attrs.put(k, v);
                            }
                        });
                        snapshot.addNode(node.get(GID).asString(), type.getLabel(), attrs);
                    }
                    return null;
                });
            }
            /* 遍历「请求的边类型」而不是 catalog 的关系表。
             *
             * 与节点同一个原因：catalog() 只含当前激活场景的关系类型。
             * 企业实例的 WORKS_ON / MEMBER_OF 不在校园的关系表里，即使调用方
             * 显式要它们，这个循环也永远走不到——结果是快照有节点、零条边。
             * 表现是「人找到了但给不出理由」，或者依赖关系匹配的检索整体返回空。
             *
             * 关系类型直接拼进 Cypher，所以先做字面校验：只允许字母数字下划线。
             * 拼错的类型名会让 Neo4j 报错，但一个被注入的字符串可能做更坏的事。 */
            for (String relKey : wantedEdges) {
                if (relKey == null || !relKey.matches("[A-Za-z0-9_]+")) {
                    log.warn("跳过非法关系类型：{}", relKey);
                    continue;
                }
                String cypher = "MATCH (a)-[r:" + relKey + "]->(b) "
                        + "RETURN a." + GID + " AS sid, b." + GID + " AS tid";
                s.executeRead((TransactionCallback<Void>) tx -> {
                    Result r = tx.run(cypher);
                    while (r.hasNext()) {
                        Record rec = r.next();
                        Value sid = rec.get("sid");
                        Value tid = rec.get("tid");
                        if (!sid.isNull() && !tid.isNull()) {
                            snapshot.addEdge(sid.asString(), tid.asString(), relKey);
                        }
                    }
                    return null;
                });
            }
        } catch (org.neo4j.driver.exceptions.Neo4jException e) {
            throw new BizException(ErrorCode.NEO4J_UNAVAILABLE, e.getMessage());
        }
        return snapshot;
    }

    /**
     * 按租户数节点。
     *
     * <p>默认租户的 gid <b>不带前缀</b>（{@code S:1}），所以不能写成 `gid STARTS WITH ''`——
     * 那会匹配全部节点，把改造前"全库计数"的偏保守口径原样搬过来。默认租户用
     * "gid 不含租户分隔符"来数。
     *
     * <p>数不出来返回 -1 而不是 0：按 0 处理会让配额形同虚设，是最危险的那种静默放宽。
     */
    @Override
    public long countNodesOfTenant(String tenantId) {
        boolean isDefault = tenantId == null || tenantId.isBlank()
                || com.campus.graph.engine.TenantContext.DEFAULT.equals(tenantId);
        String bar = String.valueOf(com.campus.graph.domain.GraphIds.TENANT_SEPARATOR);
        String cypher = isDefault
                ? "MATCH (n) WHERE NOT n." + GID + " CONTAINS '" + bar + "' RETURN count(n) AS c"
                : "MATCH (n) WHERE n." + GID + " STARTS WITH $prefix RETURN count(n) AS c";
        Map<String, Object> params = new HashMap<>();
        // 前缀是"租户 + 分隔符"，分隔符是常量，租户 id 已由 TenantContext 校验字符集
        params.put("prefix", tenantId + bar);
        try (Session s = driver().session(SessionConfig.builder().withDefaultAccessMode(AccessMode.READ).build())) {
            return s.executeRead((TransactionCallback<Long>) tx -> tx.run(cypher, params).single().get("c").asLong());
        } catch (Exception e) {
            log.warn("按租户计数失败 tenant={}：{}", tenantId, e.getMessage());
            return -1L;
        }
    }

    /**
     * 按 label 与租户前缀数节点。
     *
     * <p>label 来自 {@link GraphTypeRef#getLabel()}，是白名单枚举或场景配置里的已校验标签，
     * 不含用户可控字符串，拼接进 Cypher 不会形成注入面（与 {@link #counts()} 同一做法）。
     */
    @Override
    public long countNodesOfType(GraphTypeRef type, String tenantId) {
        boolean isDefault = tenantId == null || tenantId.isBlank()
                || com.campus.graph.engine.TenantContext.DEFAULT.equals(tenantId);
        String bar = String.valueOf(com.campus.graph.domain.GraphIds.TENANT_SEPARATOR);
        String cypher = isDefault
                ? "MATCH (n:" + type.getLabel() + ") WHERE NOT n." + GID
                        + " CONTAINS '" + bar + "' RETURN count(n) AS c"
                : "MATCH (n:" + type.getLabel() + ") WHERE n." + GID
                        + " STARTS WITH $prefix RETURN count(n) AS c";
        Map<String, Object> params = new HashMap<>();
        params.put("prefix", tenantId + bar);
        try (Session s = driver().session(SessionConfig.builder().withDefaultAccessMode(AccessMode.READ).build())) {
            return s.executeRead((TransactionCallback<Long>) tx -> tx.run(cypher, params).single().get("c").asLong());
        } catch (Exception e) {
            log.warn("按类型计数失败 label={} tenant={}：{}", type.getLabel(), tenantId, e.getMessage());
            return -1L;
        }
    }

    @Override
    public Map<String, Long> counts() {
        Map<String, Long> out = new LinkedHashMap<>();
        try (Session s = driver().session(SessionConfig.builder().withDefaultAccessMode(AccessMode.READ).build())) {
            s.executeRead((TransactionCallback<Void>) tx -> {
                out.put("nodes", tx.run("MATCH (n) RETURN count(n) AS c").single().get("c").asLong());
                out.put("edges", tx.run("MATCH ()-[r]->() RETURN count(r) AS c").single().get("c").asLong());
                return null;
            });
        } catch (Exception e) {
            out.put("nodes", -1L);
            out.put("edges", -1L);
        }
        return out;
    }

    @Override
    public boolean ping() {
        /* 探活要覆盖**全部**实例，不只是当前场景那个。
         *
         * 分实例后，企业/医院的库挂了而校园正常时，只查当前场景会给出「健康」——
         * 而实际上有一半用户打不开自己的图。健康检查的意义就是提前发现这种局部失效。 */
        boolean allOk = true;
        for (Map.Entry<String, Driver> e : router.allDrivers().entrySet()) {
            try {
                e.getValue().verifyConnectivity();
            } catch (Exception ex) {
                log.warn("Neo4j 探活失败 scene={}：{}", e.getKey(), ex.getMessage());
                allOk = false;
            }
        }
        return allOk;
    }

    @Override
    public String storeType() {
        return "neo4j";
    }

    /**
     * 解析单个节点。
     *
     * <p>属性走 {@link GraphAsOfFilter#presentProps}：直接塞 {@code node.asMap()} 会让
     * Neo4j 与内存两种存储在同一个 asOf 下给出不同的属性集（内存实现了裁剪，Neo4j 没有），
     * 这种不一致在内存在跑的单测里发现不了。asOf 为空时不裁剪，改造前行为零变化。
     */
    private void registerNode(Map<String, GraphNode> nodeMap, Map<String, String> eidToGid, Node node,
                              java.time.Instant asOf) {
        String gid = null;
        if (node.containsKey(GID)) {
            gid = node.get(GID).asString();
        } else {
            for (String label : node.labels()) {
                GraphTypeRef type = catalog().byLabel(label).orElse(null);
                if (type != null && node.containsKey(type.keyProperty())) {
                    gid = type.globalId(node.get(type.keyProperty()).asObject());
                    break;
                }
            }
        }
        if (gid == null) {
            return;
        }
        eidToGid.put(node.elementId(), gid);
        if (nodeMap.containsKey(gid)) {
            return;
        }
        List<String> labels = new ArrayList<>();
        node.labels().forEach(labels::add);
        GraphNode gn = new GraphNode(gid, labels.isEmpty() ? "Node" : labels.get(0),
                node.containsKey("name") ? node.get("name").asString() : gid);
        Map<String, Object> raw = new LinkedHashMap<>();
        node.asMap().forEach((k, v) -> {
            if (!GID.equals(k)) {
                raw.put(k, v);
            }
        });
        gn.getProps().putAll(GraphAsOfFilter.presentProps(raw, asOf));
        nodeMap.put(gid, gn);
    }

    private void registerEdge(Map<String, GraphEdge> edgeMap, Map<String, String> eidToGid, Relationship rel) {
        String source = eidToGid.get(rel.startNodeElementId());
        String target = eidToGid.get(rel.endNodeElementId());
        if (source == null || target == null) {
            return;
        }
        GraphEdge e = new GraphEdge("E:" + rel.elementId(), source, target, rel.type());
        rel.asMap().forEach((k, v) -> e.getProps().put(k, v));
        edgeMap.putIfAbsent(e.getId(), e);
    }

    /** 属性清洗：过滤 null（Neo4j 不接受 null 属性）与内部键 */
    private Map<String, Object> sanitize(Map<String, Object> props) {
        Map<String, Object> out = new HashMap<>();
        if (props == null) {
            return out;
        }
        props.forEach((k, v) -> {
            if (v != null && !GID.equals(k)) {
                out.put(k, v);
            }
        });
        return out;
    }

    /**
     * 类型目录：默认是枚举目录（campus 基线），注入场景目录后遍历与标签推断都走配置。
     * 用 setter 而不是构造参数，是为了不打断现有装配与测试的构造调用。
     */
    public void setCatalog(GraphTypeCatalog catalog) {
        this.catalog = catalog;
    }

    /** 与内存实现对齐：启动时把场景目录推进来，切换场景后由装配方再推一次。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSceneTypes(com.campus.graph.engine.GraphSceneTypes sceneTypes) {
        this.sceneTypes = sceneTypes;
    }

    private GraphTypeCatalog catalog() {
        com.campus.graph.engine.GraphSceneTypes types = this.sceneTypes;
        if (types != null) {
            return types.catalog();
        }
        GraphTypeCatalog local = this.catalog;
        return local == null ? GraphTypeCatalog.ofEnums() : local;
    }

    /** Neo4j 内统一用字符串主键，便于跨类型处理 */
    private Object rawId(String id) {
        return stripPrefix(id);
    }

    static String stripPrefix(String id) {
        if (id == null) {
            return null;
        }
        int idx = id.indexOf(':');
        return idx < 0 ? id : id.substring(idx + 1);
    }
}
