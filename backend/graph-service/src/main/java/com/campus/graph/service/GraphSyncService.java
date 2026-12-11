package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphResultDao;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphIds;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RelationTypeRef;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.dto.GraphSyncMessage;
import com.campus.graph.dto.SyncResultVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 图同步服务 —— <b>Neo4j 唯一写者闸门</b>（项目负责人确认 Q-D1 / 架构 ADR-07）。
 *
 * <p>所有外部变更（Kafka {@code campus.graph.sync} 或运维补数 HTTP）都必须经过本类：
 * <ol>
 *   <li>白名单校验节点/关系类型，拼 Cypher 前先过 {@link GraphTypeCatalog}（campus 下由枚举生成，
 *       配置驱动场景下由场景配置生成）；</li>
 *   <li>边数上限 {@code graph.sync.max-edges-per-message}，防单条消息拖垮写入；</li>
 *   <li>幂等：同一 {@code eventId} 重复投递只处理一次（Kafka at-least-once 语义兜底）；</li>
 *   <li>审计：成功/失败都写 {@code campus_graph.graph_sync_log}。</li>
 * </ol>
 */
@Service
public class GraphSyncService {

    private static final Logger log = LoggerFactory.getLogger(GraphSyncService.class);

    private final GraphStore graphStore;
    private final GraphResultDao resultDao;
    private final GraphProperties props;
    /** 场景装配：为 null 时退回枚举目录，保证不装 Spring 的单测与旧调用方行为不变 */
    private final GraphSceneTypes sceneTypes;
    /** 租户配额。为 null 时不启用配额判定，行为与改造前一致。 */
    private final TenantQuotaService quotaService;
    /** 简单的有界幂等缓存：eventId -> 处理时间，防止 Kafka 重复投递导致重复写 */
    private final Map<String, Long> processedEvents = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                private static final long serialVersionUID = 1L;

                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > 4096;
                }
            });

    public GraphSyncService(GraphStore graphStore, GraphResultDao resultDao, GraphProperties props) {
        this(graphStore, resultDao, props, null);
    }

    public GraphSyncService(GraphStore graphStore, GraphResultDao resultDao, GraphProperties props,
                            GraphSceneTypes sceneTypes) {
        this(graphStore, resultDao, props, sceneTypes, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public GraphSyncService(GraphStore graphStore, GraphResultDao resultDao, GraphProperties props,
                            GraphSceneTypes sceneTypes, TenantQuotaService quotaService) {
        this.graphStore = graphStore;
        this.resultDao = resultDao;
        this.props = props;
        this.sceneTypes = sceneTypes;
        this.quotaService = quotaService;
    }

    /** 当前生效的类型目录。campus 场景下等价于枚举，行为与改造前一致。 */
    /**
     * 当前生效场景 id，落审计用。
     *
     * <p>取的是场景目录的 id 而不是猜标签：K-04 确认后这一列是精确值，
     * 面板不再需要标注"推断"。
     */
    private String currentSceneId() {
        GraphTypeCatalog cat = sceneTypes == null ? null : sceneTypes.catalog();
        return cat == null ? null : cat.sceneId();
    }

    private GraphTypeCatalog catalog() {
        return sceneTypes == null ? GraphTypeCatalog.ofEnums() : sceneTypes.catalog();
    }

    private GraphTypeRef requireType(String text) {
        return catalog().byLabel(text).orElseThrow(() -> new BizException(
                ErrorCode.PARAM_INVALID, "未知节点类型 " + text));
    }

    private RelationTypeRef requireRelation(String text) {
        return catalog().relation(text).orElseThrow(() -> new BizException(
                ErrorCode.PARAM_INVALID, "未知关系类型 " + text));
    }

    /**
     * 处理一条同步消息。
     *
     * @throws BizException 参数非法（40001）
     */
    public SyncResultVO apply(GraphSyncMessage msg, String source) {
        // 校验也要留审计：非法消息（越权/注入尝试）是最需要追溯的
        try {
            validate(msg);
        } catch (BizException e) {
            resultDao.logSync(msg == null ? null : msg.getOp(), msg == null ? null : msg.getNodeType(),
                    msg == null ? null : numericIdOrNull(msg.getNodeId()), 0,
                    source == null ? "KAFKA" : source, currentSceneId(), false, e.getMessage());
            throw e;
        }
        if (msg.getEventId() != null && !msg.getEventId().isBlank()) {
            if (processedEvents.putIfAbsent(msg.getEventId(), System.currentTimeMillis()) != null) {
                log.info("重复事件 {}，跳过（幂等）", msg.getEventId());
                SyncResultVO dup = new SyncResultVO(0, 0);
                dup.setOp(msg.getOp());
                dup.setNodeType(msg.getNodeType());
                dup.setNodeId(msg.getNodeId());
                return dup;
            }
        }

        // 配额判定放在类型校验之后、写入之前：非法类型的消息不该占用事件速率额度，
        // 而超配额的消息必须在动图之前被挡住
        if (quotaService != null) {
            String tenant = com.campus.graph.engine.TenantContext.currentOrDefault();
            quotaService.acquireEvent(tenant);
            boolean upsert = msg.getOp() == null || !"DELETE".equalsIgnoreCase(msg.getOp().trim());
            if (upsert && !graphStore.nodeExists(requireType(msg.getNodeType()), msg.getNodeId())) {
                quotaService.assertNodeQuota(tenant, 1);
            }
        }

        GraphTypeRef type = requireType(msg.getNodeType());
        Long nodeIdNumeric = numericIdOrNull(msg.getNodeId());
        int written = 0;
        int edgesWritten = 0;
        try {
            String op = msg.getOp() == null ? "UPSERT" : msg.getOp().trim().toUpperCase();
            if ("DELETE".equals(op)) {
                boolean removed = graphStore.deleteNode(type, msg.getNodeId());
                written = removed ? 1 : 0;
            } else if ("UPSERT".equals(op)) {
                graphStore.upsertNode(type, msg.getNodeId(), msg.getProps());
                written = 1;
                for (GraphSyncMessage.EdgeSpec spec : msg.getEdges()) {
                    RelationTypeRef rel = requireRelation(spec.getType());
                    // 边的起点类型即本条消息的节点类型，终点类型由关系定义决定
                    GraphTypeRef toType = rel.resolveTo();
                    if (toType == null) {
                        toType = catalog().byLabel(rel.getTo()).orElse(null);
                    }
                    if (toType == null || !rel.allows(type, toType)) {
                        log.warn("跳过类型不匹配的边 {} {}->{}", rel.key(), type.getLabel(), rel.getTo());
                        continue;
                    }
                    /* toType 必须一起传下去。
                     *
                     * 这里已经算好了终点类型并做过 allows(type, toType) 校验，
                     * 但旧调用不带 toType，存储层会自己再猜一次（退回 rel.resolveTo() 的第一个候选）。
                     * 多候选终点的关系上，两处猜的可能不是同一个，
                     * 写出来的边就会指向不存在的节点——与 RISK-VOUCH-01 是同一类错。
                     * 校验过什么类型，就写什么类型。 */
                    boolean ok = graphStore.upsertEdge(type, msg.getNodeId(), rel, toType, spec.getTo(), spec.getProps());
                    if (ok) {
                        edgesWritten++;
                    } else {
                        log.warn("边写入失败（终点不存在？）{} {}->{}", rel.key(), msg.getNodeId(), spec.getTo());
                    }
                }
            } else {
                throw new BizException(ErrorCode.PARAM_INVALID, "op 仅支持 UPSERT/DELETE，收到 " + op);
            }
            resultDao.logSync(msg.getOp(), type.getLabel(), nodeIdNumeric, edgesWritten,
                    source == null ? "KAFKA" : source, currentSceneId(), true, null);
            SyncResultVO vo = new SyncResultVO(written, edgesWritten);
            vo.setOp(msg.getOp());
            vo.setNodeType(type.getLabel());
            vo.setNodeId(msg.getNodeId());
            return vo;
        } catch (BizException e) {
            resultDao.logSync(msg.getOp(), msg.getNodeType(), nodeIdNumeric, edgesWritten,
                    source == null ? "KAFKA" : source, currentSceneId(), false, e.getMessage());
            throw e;
        } catch (Exception e) {
            resultDao.logSync(msg.getOp(), msg.getNodeType(), nodeIdNumeric, edgesWritten,
                    source == null ? "KAFKA" : source, currentSceneId(), false, e.getMessage());
            throw new BizException(ErrorCode.INTERNAL_ERROR, "图同步失败：" + e.getMessage());
        }
    }

    /** 消息级校验：任何一项不过都不落图 */
    public void validate(GraphSyncMessage msg) {
        if (msg == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "消息体为空");
        }
        if (msg.getNodeType() == null || msg.getNodeType().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "nodeType 不能为空");
        }
        if (msg.getNodeId() == null || msg.getNodeId().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "nodeId 不能为空");
        }
        requireType(msg.getNodeType());
        if (msg.getEdges().size() > props.getSync().getMaxEdgesPerMessage()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "单条消息边数 " + msg.getEdges().size() + " 超过上限 " + props.getSync().getMaxEdgesPerMessage());
        }
        for (GraphSyncMessage.EdgeSpec spec : msg.getEdges()) {
            if (spec.getType() == null || spec.getTo() == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "边必须同时提供 type 与 to");
            }
            requireRelation(spec.getType());
        }
    }

    /**
     * 业务主键统一按字符串处理。
     *
     * <p>为什么不再强制数字：campus 的学号是数字，接单/位置场景的单号、围栏码是字符串。
     * 内核若限定数字，等于把抽象做回单一业务域。审计表的 node_id 仍是 BIGINT（历史结构），
     * 非数字主键写 null 并在 error 列保留原文，不为审计字段改动线上表结构。
     */
    private Long numericIdOrNull(String id) {
        if (id == null) {
            return null;
        }
        String tenantFree = GraphIds.stripTenant(id);
        String raw = tenantFree.contains(":") ? tenantFree.substring(tenantFree.indexOf(':') + 1) : tenantFree;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
