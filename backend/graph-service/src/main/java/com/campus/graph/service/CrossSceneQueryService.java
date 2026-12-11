package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.GraphAsOfFilter;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.GraphView;
import com.campus.graph.dto.CrossSceneQueryRequest;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.SceneConfigException;
import com.campus.graph.engine.SceneConfigLoader;
import com.campus.graph.engine.SceneModel;
import com.campus.graph.engine.SceneRegistry;
import com.campus.graph.engine.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 跨场景只读联合查询（契约 §4.17）。
 *
 * <h3>跨场景不等于跨租户</h3>
 * 本类能在一次请求里查多个<b>场景</b>，但租户只有一个，且来自 {@link TenantContext}——
 * 请求体里没有租户字段，也不接受。这是刻意的：入参一旦能指定租户，
 * 越权就只差改一个字符串，而"跨场景"这个新能力会被当成"跨租户"的借口。
 *
 * <p>租户隔离不是本类新做的判断，而是既有机制的必然结果：节点的图 id 由
 * {@code GraphIds.apply} 加租户前缀，不同租户的同名节点在存储层就是两个 id。
 * 本类只负责「在同一租户内，按多个场景各自的类型目录分别查询」，不触碰 id 生成。
 *
 * <h3>为什么不能复用 {@link GraphQueryService}</h3>
 * 它解析中心类型用的是 {@code sceneTypes.catalog()}——<b>当前激活场景</b>的目录。
 * 一次只能有一个激活场景，所以查第二个场景时类型解析必然失败（或更糟：解析到
 * 第一个场景的同名类型上，查出别的东西）。本类改为按场景逐个取目录。
 *
 * <h3>性能约束</h3>
 * 三重上限，缺一不可：
 * <ol>
 *   <li>场景数 ≤ {@link CrossSceneQueryRequest#MAX_SCENES}（5）：每个场景是一次独立查询；</li>
 *   <li>单场景 limit ≤ {@code graph.query.max-limit}（500），且按租户配额再收敛；</li>
 *   <li>总节点数 ≤ {@code graph.query.cross-scene-max-nodes}（默认 1000）与
 *       总耗时 ≤ {@code graph.query.cross-scene-timeout-ms}（默认 2000），
 *       任一触顶即停止后续场景并在 stats 里如实标 {@code partial=true}。</li>
 * </ol>
 * 第三重是跨场景特有的：单场景都在限内，五个场景加起来仍可能把一次请求拖到秒级以上。
 * 触顶时返回已经查到的部分并标明「没查完」，比返回一个超时错误更有用——
 * 运维至少知道前几个场景是什么情况。
 */
@Service
public class CrossSceneQueryService {

    private static final Logger log = LoggerFactory.getLogger(CrossSceneQueryService.class);

    /** 单个场景结果在出参里的键名。 */
    public static final String FIELD_SCENES = "scenes";
    public static final String FIELD_TOTALS = "totals";

    private final GraphStore graphStore;
    private final GraphProperties props;
    private final GraphSceneTypes sceneTypes;
    private final G6Formatter g6Formatter;
    private final TenantQuotaService quotaService;

    /**
     * 容器装配入口。
     *
     * <p>必须显式标 {@code @Autowired}：本类有两个构造器，Spring 不猜"哪个是注入用的"，
     * 会去找无参构造器并报 {@code NoSuchMethodException} 让服务起不来
     * （实测踩到：全量 495 项里 67 项因上下文装配失败而红）。选五参这个，
     * 因为四参那个的语义是"不启用配额收敛"，只该由测试与离线脚本调用。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public CrossSceneQueryService(GraphStore graphStore, GraphProperties props,
                                  GraphSceneTypes sceneTypes, G6Formatter g6Formatter,
                                  TenantQuotaService quotaService) {
        this.graphStore = graphStore;
        this.props = props;
        this.sceneTypes = sceneTypes;
        this.g6Formatter = g6Formatter;
        this.quotaService = quotaService;
    }

    /** 供不装 Spring 的单测构造：不启用配额收敛，与改造前的单场景路径同口径。 */
    public CrossSceneQueryService(GraphStore graphStore, GraphProperties props,
                                  GraphSceneTypes sceneTypes, G6Formatter g6Formatter) {
        this(graphStore, props, sceneTypes, g6Formatter, null);
    }

    /**
     * 执行跨场景联合查询。
     *
     * @throws BizException 40001 场景列表/类型/asOf 非法；10001 深度超限；
     *                      42901 场景数超上限（复用配额码，语义同属"请求面太大"）
     */
    public Map<String, Object> query(CrossSceneQueryRequest req) {
        List<String> sceneIds = normalizeSceneIds(req.getSceneIds());
        int depth = req.getDepth() == null ? 1 : req.getDepth();
        if (depth > props.getQuery().getMaxDepth()) {
            throw new BizException(ErrorCode.DEPTH_EXCEEDED,
                    "请求 " + depth + " 跳，最大 " + props.getQuery().getMaxDepth() + " 跳");
        }
        int limit = req.getLimit() == null ? props.getQuery().getDefaultLimit() : req.getLimit();
        int requestedLimit = limit;
        boolean limitClamped = false;
        if (quotaService != null) {
            TenantQuotaService.ClampResult clamp = quotaService.clampLimit(
                    TenantContext.currentOrDefault(), limit, props.getQuery().getMaxLimit());
            limit = clamp.limit();
            limitClamped = clamp.clamped();
        } else if (limit > props.getQuery().getMaxLimit()) {
            limit = props.getQuery().getMaxLimit();
            limitClamped = true;
        }

        // asOf 为空表示"查当前视图"，不是"asOf 写错了"：GraphAsOfFilter.parse 把空值
        // 当成非法入参（它只负责解析非空值），所以这里必须先判空再调用
        Instant asOf = null;
        String asOfText = req.getAsOf();
        if (asOfText != null && !asOfText.isBlank()) {
            try {
                asOf = GraphAsOfFilter.parse(asOfText);
            } catch (IllegalArgumentException e) {
                throw new BizException(ErrorCode.PARAM_INVALID, e.getMessage());
            }
        }

        String tenant = TenantContext.currentOrDefault();
        int maxNodes = props.getQuery().getCrossSceneMaxNodes();
        long timeoutMs = props.getQuery().getCrossSceneTimeoutMs();
        long start = System.currentTimeMillis();

        List<Map<String, Object>> scenes = new ArrayList<>(sceneIds.size());
        int totalNodes = 0;
        int totalEdges = 0;
        boolean partial = false;
        String partialReason = null;

        for (String sceneId : sceneIds) {
            long elapsed = System.currentTimeMillis() - start;
            if (elapsed > timeoutMs) {
                partial = true;
                partialReason = "总耗时超过 " + timeoutMs + "ms，剩余场景未执行：" + sceneId;
                break;
            }
            if (totalNodes >= maxNodes) {
                partial = true;
                partialReason = "累计节点数已达上限 " + maxNodes + "，剩余场景未执行：" + sceneId;
                break;
            }

            Map<String, Object> sceneResult = queryOne(sceneId, req.getCenterType(), req.getCenterId(),
                    depth, limit, asOf, tenant, maxNodes - totalNodes);
            scenes.add(sceneResult);

            Object nodes = sceneResult.get("nodeCount");
            Object edges = sceneResult.get("edgeCount");
            if (nodes instanceof Number n) {
                totalNodes += n.intValue();
            }
            if (edges instanceof Number e) {
                totalEdges += e.intValue();
            }
        }

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("requestedScenes", sceneIds.size());
        totals.put("queriedScenes", scenes.size());
        totals.put("nodeCount", totalNodes);
        totals.put("edgeCount", totalEdges);
        totals.put("costMs", System.currentTimeMillis() - start);

        Map<String, Object> out = new LinkedHashMap<>();
        // 租户显式回传：调用方要能确认"这次查的是哪个租户"，而不是从 id 前缀反推
        out.put("tenantId", tenant);
        out.put("centerType", req.getCenterType());
        out.put("centerId", req.getCenterId());
        out.put("depth", depth);
        out.put("limit", limit);
        out.put("limitClamped", limitClamped);
        if (requestedLimit != limit) {
            out.put("requestedLimit", requestedLimit);
        }
        out.put("asOf", asOf == null ? null : GraphAsOfFilter.format(asOf));
        out.put("partial", partial);
        out.put("partialReason", partialReason);
        out.put(FIELD_SCENES, scenes);
        out.put(FIELD_TOTALS, totals);

        if (partial) {
            log.warn("跨场景查询未完成 tenant={} requested={} queried={} reason={}",
                    tenant, sceneIds.size(), scenes.size(), partialReason);
        } else {
            log.info("跨场景查询完成 tenant={} scenes={} nodes={} cost={}ms",
                    tenant, scenes.size(), totalNodes, totals.get("costMs"));
        }
        return out;
    }

    /**
     * 查单个场景。
     *
     * <p>单个场景失败（配置缺失、类型不存在、被熔断）只让这一条标 {@code error}，
     * 不中断整批：跨场景查询的价值就在于"我一次看到全部场景的情况"，
     * 一个场景配错了不该让另外四个的信息也拿不到。
     */
    private Map<String, Object> queryOne(String sceneId, String centerType, String centerId,
                                         int depth, int limit, Instant asOf, String tenant,
                                         int nodeBudget) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sceneId", sceneId);
        try {
            SceneModel model = loadScene(tenant, sceneId);
            // 用指定场景的模型构建目录：不是当前激活场景的目录，
            // 复用激活目录会让第二个场景的类型解析落到第一个场景的定义上
            GraphTypeCatalog catalog = GraphSceneTypes.catalogOf(model);
            GraphTypeRef type = catalog.byLabel(centerType).orElse(null);
            if (type == null) {
                result.put("status", "type-unsupported");
                result.put("error", "场景 " + sceneId + " 不支持节点类型 " + centerType
                        + "，可选：" + String.join("/", catalog.labels()));
                return result;
            }
            // 单场景也受总预算约束：剩 100 个节点的预算时，这个场景最多查 100 个
            int effectiveLimit = Math.max(1, Math.min(limit, nodeBudget));
            boolean clamped = effectiveLimit < limit;
            /* 切到目标场景的图实例再查。
             *
             * 分实例后每个业务域连自己的 Neo4j，GraphStore 默认按「调用者所属场景」
             * 选库。跨场景查询要查的是**别的**场景，不切换就只会查到调用者自己那份，
             * 另外两个场景恒为空——功能看着还在，数据永远是 0。 */
            GraphView view = com.campus.graph.dao.SceneGraphRouter.inScene(sceneId, () ->
                    asOf == null
                            ? graphStore.findSubgraph(type, centerId, depth, effectiveLimit)
                            : graphStore.findSubgraphAsOf(type, centerId, depth, effectiveLimit, asOf));
            result.put("status", "ok");
            result.put("centerTypeLabel", type.getLabel());
            result.put("centerGlobalId", type.globalId(centerId));
            result.put("nodeCount", view.getNodes() == null ? 0 : view.getNodes().size());
            result.put("edgeCount", view.getEdges() == null ? 0 : view.getEdges().size());
            result.put("limit", effectiveLimit);
            result.put("limitClampedByBudget", clamped);
            result.put("nodes", view.getNodes());
            result.put("edges", view.getEdges());
            result.put("g6", g6Formatter.toG6(view));
        } catch (SceneConfigException e) {
            // 配置缺失/被熔断：这一条标错，其它场景继续
            result.put("status", "scene-unavailable");
            result.put("error", e.getMessage());
        } catch (BizException e) {
            // 单场景查询里"中心节点不存在"是 40002（与既有 §4.1 一致，不在这里改成空结果）。
            // 跨场景时它只影响这一条：一个场景里没有这个节点，不代表别的场景里也没有。
            // 若把它整体抛出去，调用方会以为整个跨场景查询失败，而实际只是其中一条空。
            if (e.getCode() == ErrorCode.TARGET_NOT_FOUND.getCode()) {
                result.put("status", "node-not-found");
                result.put("error", e.getMessage());
                result.put("nodeCount", 0);
                result.put("edgeCount", 0);
            } else {
                result.put("status", "failed");
                result.put("error", e.getMessage());
            }
        } catch (RuntimeException e) {
            result.put("status", "failed");
            result.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            log.warn("跨场景查询单场景失败 scene={} err={}", sceneId, e.getMessage());
        }
        return result;
    }

    /**
     * 加载指定场景。
     *
     * <p>不复用 {@code registryOrNull().active()}：那是"当前激活场景"，
     * 而这里要的是<b>任意指定</b>场景。用加载器直接 load，租户仍是当前请求的租户，
     * 因此加载出来的场景仍然属于本租户（租户目录优先于共享目录，见 SceneConfigLoader）。
     */
    private SceneModel loadScene(String tenant, String sceneId) {
        SceneRegistry registry = sceneTypes.registryOrNull();
        if (registry == null) {
            throw new SceneConfigException("场景配置未加载，无法跨场景查询");
        }
        SceneConfigLoader loader = registry.loader();
        return loader.load(tenant, sceneId);
    }

    /**
     * 归一场景列表：去空、去重、校验数量上限。
     *
     * <p>重复场景直接去重而不是报错：调用方从别的接口拼出列表时重复很常见，
     * 为这个报错只会让人多绕一步，去重后语义仍然是"查这些场景"。
     */
    private List<String> normalizeSceneIds(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "sceneIds 不能为空");
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String s : raw) {
            if (s != null && !s.isBlank()) {
                unique.add(s.trim());
            }
        }
        if (unique.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "sceneIds 不能为空");
        }
        if (unique.size() > CrossSceneQueryRequest.MAX_SCENES) {
            // 用 42901（配额段）而不是 40001：语义是"请求面太大"，不是"参数写错"，
            // 与单场景 limit 超限被收敛、场景数超限被拒属于同一族
            throw new BizException(ErrorCode.TENANT_QUOTA_EXCEEDED,
                    "一次最多联合查询 " + CrossSceneQueryRequest.MAX_SCENES + " 个场景，"
                            + "请求了 " + unique.size() + " 个");
        }
        return List.copyOf(unique);
    }
}
