package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.GraphAsOfFilter;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.GraphView;
import com.campus.graph.dto.GraphQueryRequest;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.ScenePrivacy;
import com.campus.graph.engine.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 图查询服务（docs/API契约.md §4.1）。
 *
 * <p>性能红线（项目负责人确认 Q-A / ADR-01）：图 2 跳查询 ≤1s。
 * 落地手段有两条，缺一不可：
 * <ol>
 *   <li><b>硬限制</b>：depth ≤ 2、limit ≤ 500，超过直接拒绝或收敛，防止一次拉爆全图；</li>
 *   <li><b>超时</b>：Neo4j 侧 depth 只拼 1/2，limit 走参数；服务端另有连接超时兜底。</li>
 * </ol>
 */
@Service
public class GraphQueryService {

    private static final Logger log = LoggerFactory.getLogger(GraphQueryService.class);

    private final GraphStore graphStore;
    private final G6Formatter g6Formatter;
    private final GraphProperties props;
    private final GraphSceneTypes sceneTypes;
    /** 隐私扰动器。默认是关闭态，改造后数值与改造前一致。 */
    private final ScenePrivacy privacy;
    /**
     * 租户配额。为 null 时不启用租户级 limit 收敛，行为与改造前一致
     * （不装 Spring 的单测与旧调用方不必为此改构造）。
     */
    private final TenantQuotaService quotaService;
    /**
     * 3D 星图派生器。为 null 时不产出 render 段，行为与改造前一致——
     * 不装 Spring 的单测与旧调用方不必为此改构造。
     */
    private volatile StarMapFormatter starMapFormatter;

    public GraphQueryService(GraphStore graphStore, G6Formatter g6Formatter, GraphProperties props) {
        this(graphStore, g6Formatter, props, null, ScenePrivacy.disabled());
    }

    public GraphQueryService(GraphStore graphStore, G6Formatter g6Formatter, GraphProperties props,
                             GraphSceneTypes sceneTypes) {
        this(graphStore, g6Formatter, props, sceneTypes, ScenePrivacy.disabled());
    }

    public GraphQueryService(GraphStore graphStore, G6Formatter g6Formatter, GraphProperties props,
                             GraphSceneTypes sceneTypes, ScenePrivacy privacy) {
        this(graphStore, g6Formatter, props, sceneTypes, privacy, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public GraphQueryService(GraphStore graphStore, G6Formatter g6Formatter, GraphProperties props,
                             GraphSceneTypes sceneTypes, ScenePrivacy privacy,
                             TenantQuotaService quotaService) {
        this.graphStore = graphStore;
        this.g6Formatter = g6Formatter;
        this.props = props;
        this.sceneTypes = sceneTypes;
        this.privacy = privacy == null ? ScenePrivacy.disabled() : privacy;
        this.quotaService = quotaService;
    }

    /** 由容器注入星图派生器；单测不注入时 render 段保持空 Map。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setStarMapFormatter(StarMapFormatter starMapFormatter) {
        this.starMapFormatter = starMapFormatter;
    }

    /**
     * 统一的响应装配：g6 段与 render 段都在这里挂，避免两条查询路径各写一遍、
     * 改了一处忘另一处导致 asOf 视图没有 render 段。
     */
    private void attachFormats(GraphView view) {
        view.setG6(g6Formatter.toG6(view));
        StarMapFormatter formatter = this.starMapFormatter;
        if (formatter != null) {
            view.setRender(formatter.toRender(view));
        }
    }

    /**
     * 子图查询。
     *
     * @throws BizException 10001 深度超限；40002 中心节点不存在
     */
    public GraphView query(GraphQueryRequest req) {
        // 中心节点类型来自场景配置：换业务域时这里不需要改代码
        GraphTypeRef centerType = resolveCenterType(req.getCenterType());
        int depth = req.getDepth() == null ? 1 : req.getDepth();
        int limit = req.getLimit() == null ? props.getQuery().getDefaultLimit() : req.getLimit();

        // 深度超限：直接拒绝（错误码 10001），而不是静默截断——避免前端以为拿到全图
        if (depth > props.getQuery().getMaxDepth()) {
            throw new BizException(ErrorCode.DEPTH_EXCEEDED,
                    "请求 " + depth + " 跳，最大 " + props.getQuery().getMaxDepth() + " 跳");
        }
        // limit 超限：收敛到上限并在 stats 标记，保证接口可用性。
        // 上限取"全局性能红线"与"租户配额"的较小值：租户配额只能更严，不能突破 ADR-01 的 500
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

        long start = System.currentTimeMillis();
        GraphView view = graphStore.findSubgraph(centerType, req.getCenterId(), depth, limit);
        long cost = System.currentTimeMillis() - start;

        view.getStats().put("depth", depth);
        view.getStats().put("limit", limit);
        view.getStats().put("limitClamped", limitClamped);
        view.getStats().put("costMs", cost);
        // 显式标 false：不带 asOf 的响应也要有这一位，前端才知道"不是历史视图"而不是"字段缺失"
        view.getStats().put("asOfApplied", false);
        attachFormats(view);

        if (cost > 1000) {
            log.warn("图查询超过 1s 红线 studentType={} centerId={} depth={} limit={} cost={}ms",
                    centerType, req.getCenterId(), depth, limit, cost);
        }
        return view;
    }

    /**
     * 截至某时刻的子图查询。
     *
     * <p>与 {@link #query} 共用同一套 depth/limit 约束：asOf 只改变"看哪些边"，
     * 不该让调用方绕过性能红线。asOf 为空时退化为当前视图。
     *
     * @throws BizException 40001 asOf 格式非法；10001 深度超限；40002 中心节点不存在
     */
    public GraphView queryAsOf(GraphQueryRequest req, String asOf) {
        java.time.Instant instant;
        try {
            instant = GraphAsOfFilter.parse(asOf);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, e.getMessage());
        }
        return queryWithInstant(req, instant);
    }

    /**
     * asOf 从 DTO 取（Controller 不再单独透传）。DTO 里为空时退化为当前视图。
     *
     * @throws BizException 40001 asOf 格式非法；10001 深度超限；40002 中心节点不存在
     */
    public GraphView queryAsOf(GraphQueryRequest req) {
        String raw = req.getAsOf();
        if (raw == null || raw.isBlank()) {
            return query(req);
        }
        return queryAsOf(req, raw);
    }

    /**
     * 解析中心节点类型。
     *
     * <p>错误消息带上当前场景的可选类型：换场景后"仅支持 STUDENT/COURSE/..."这类固定清单
     * 反而误导排查，而"当前场景 campus 不支持类型 X，可选：..."能直接告诉调用方该传什么。
     */
    private GraphTypeRef resolveCenterType(String label) {
        /* 类型目录按「请求者所属场景」取：医院账号带 X-User-Scene=hospital 时
         * 必须按医院场景判 PATIENT 合法，而不是按全局场景（管理员可能停在 campus）。
         * 三场景图共存后节点都在库里，按全局场景判会把用户自己的数据判成非法类型。 */
        com.campus.graph.domain.GraphTypeCatalog catalog;
        String bound = boundSceneId();
        if (sceneTypes == null) {
            catalog = com.campus.graph.domain.GraphTypeCatalog.ofEnums();
        } else {
            catalog = bound == null ? sceneTypes.catalog() : sceneTypes.catalogForScene(bound);
        }
        var direct = catalog.byLabel(label);
        if (direct.isPresent()) {
            return direct.get();
        }
        /* 回退到跨场景查找：三场景图共存，节点都在库里，
         * 不该因为「当前激活场景」是别的域就把合法类型判成非法
         *（实测：全局停在 campus 时员工端图谱查 EMPLOYEE 直接 40001）。
         * 只在全部场景都没有该标签时才报错。 */
        if (sceneTypes != null) {
            var anyScene = sceneTypes.findTypeAnyScene(label, bound);
            if (anyScene != null) {
                return anyScene;
            }
        }
        throw new BizException(ErrorCode.PARAM_INVALID,
                "不支持节点类型 " + label
                        + "，可选：" + String.join("/", catalog.labels()));
    }

    /** 请求头里的账号绑定场景；无（管理员/运维脚本）时返回 null 表示跟随全局。 */
    private String boundSceneId() {
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes s) {
                String v = s.getRequest().getHeader("X-User-Scene");
                return v == null || v.isBlank() ? null : v;
            }
        } catch (Throwable ignored) {
            // 无 web 上下文（内部调用/单测）时走全局
        }
        return null;
    }

    /** 内部共用实现：asOf 已解析成 Instant，null 表示不按时间过滤。 */
    private GraphView queryWithInstant(GraphQueryRequest req, java.time.Instant asOf) {
        GraphTypeRef centerType = resolveCenterType(req.getCenterType());
        int depth = req.getDepth() == null ? 1 : req.getDepth();
        int limit = req.getLimit() == null ? props.getQuery().getDefaultLimit() : req.getLimit();
        if (depth > props.getQuery().getMaxDepth()) {
            throw new BizException(ErrorCode.DEPTH_EXCEEDED,
                    "请求 " + depth + " 跳，最大 " + props.getQuery().getMaxDepth() + " 跳");
        }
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
        long start = System.currentTimeMillis();
        GraphView view = asOf == null
                ? graphStore.findSubgraph(centerType, req.getCenterId(), depth, limit)
                : graphStore.findSubgraphAsOf(centerType, req.getCenterId(), depth, limit, asOf);
        long cost = System.currentTimeMillis() - start;
        view.getStats().put("depth", depth);
        view.getStats().put("limit", limit);
        view.getStats().put("limitClamped", limitClamped);
        view.getStats().put("costMs", cost);
        // asOfApplied 以存储层的实际能力为准：不支持时间窗的实现会如实标 false，
        // 这里再补一次兜底，避免"服务端以为过滤了、存储层其实没过滤"
        if (asOf != null) {
            view.getStats().put("asOf", GraphAsOfFilter.format(asOf));
            view.getStats().putIfAbsent("asOfApplied", true);
        } else {
            view.getStats().putIfAbsent("asOfApplied", false);
        }
        attachFormats(view);
        if (cost > 1000) {
            log.warn("图查询超过 1s 红线 centerType={} centerId={} depth={} limit={} asOf={} cost={}ms",
                    centerType, req.getCenterId(), depth, limit, asOf, cost);
        }
        return view;
    }

    /**
     * 图谱规模概览，供大屏 graphSummary 与健康检查使用（API §7 大屏）。
     *
     * <p>节点与边数属于统计类输出，开着隐私扰动时要加噪：这类数字能反推出
     * "某个班级多少人""某个社团多大"，是典型的可量化泄漏点。
     * 但 {@code ready} 与 {@code store} 必须是确定值——它们决定大屏与健康检查
     * 的显示分支，抖动会让页面在"有数据"和"没数据"之间闪。
     */
    public Map<String, Object> overview() {
        Map<String, Long> counts = graphStore.counts();
        // 存储层用 nodes/edges 作键，对外字段是 nodeCount/edgeCount。先在内部键上取真值，
        // 再按开关决定是否加噪，最后统一换成对外字段名——关闭态不能因为换名把值取丢。
        long nodes = counts.getOrDefault("nodes", 0L);
        long edges = counts.getOrDefault("edges", 0L);
        Boolean budgetExhausted = null;
        if (privacy.perturbEnabled()) {
            // 走 ScenePrivacy 而不是直接调 guard：预算记账在那里。
            // 用批量接口而不是逐字段申请：一次 overview 是<b>一个查询</b>，
            // 按字段扣会把同一个查询算成两个，预算消耗翻倍。
            Map<String, Long> noisy = privacy.perturbAggregateCounts("overview",
                    Map.of("nodes", nodes, "edges", edges));
            if (noisy == null) {
                // 预算耗尽：不下发这两个数字，而不是下发一个没有 DP 保证的值。
                // 字段留 null，前端显示"—"，与「真的 0 个节点」区分得开。
                budgetExhausted = true;
                nodes = 0L;
                edges = 0L;
            } else {
                nodes = noisy.getOrDefault("nodes", nodes);
                edges = noisy.getOrDefault("edges", edges);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nodeCount", budgetExhausted != null ? null : nodes);
        out.put("edgeCount", budgetExhausted != null ? null : edges);
        out.put("store", graphStore.storeType());
        // ready 用真实值判定：扰动的节点数正好落在 0 附近时，不能把有数据的库报成空库
        out.put("ready", counts.getOrDefault("nodes", 0L) > 0);
        if (privacy.perturbEnabled()) {
            out.put("perturbed", budgetExhausted == null);
            out.put("epsilon", privacy.config().epsilon());
            out.put("privacyLevel", privacy.level().code());
            if (budgetExhausted != null) {
                // 如实说明为什么没有数字：否则前端看到 null 会以为是故障
                out.put("budgetExhausted", true);
                out.put("budgetNote", "隐私预算已耗尽，本次不下发统计值；请等待预算周期重置");
            }
        }
        return out;
    }
}
