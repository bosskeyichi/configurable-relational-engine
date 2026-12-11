package com.campus.graph.controller;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.common.R;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RelationType;
import com.campus.graph.dto.ReplayRequest;
import com.campus.graph.engine.EventKeyReplayService;
import com.campus.graph.engine.ReplayLinkageService;
import com.campus.graph.service.TenantUsageService;
import com.campus.graph.service.GraphBulkLoadService;
import com.campus.graph.service.GraphDataset;
import com.campus.graph.service.GraphObservedAtBackfillService;
import com.campus.graph.engine.SceneRegistry;
import com.campus.graph.service.AnnotatedDemoLoader;
import com.campus.graph.service.DemoDataGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运维/演示用的图数据导入接口（内部，需 X-Internal-Token）。
 *
 * <p>为什么需要它：full 档图数据由 Spark 从 MySQL ODS 导出后经 {@code 02-load-all.cypher} 灌进 Neo4j；
 * lite 档与现场演示没有 Spark，需要一条"一键灌图"的通道，否则前端 G6 是无数据的白板。
 *
 * <p>注意：本接口同样受"单写者"约束——数据最终仍只经 {@link GraphBulkLoadService}
 * 写入 Neo4j，不绕过 graph-service（ADR-07）。存量属性观测时间的补写同理，
 * 走 {@link GraphObservedAtBackfillService} 与存储层接口，不直连库。
 */
@RestController
@RequestMapping("/api/graph/admin")
public class GraphAdminController {

    /** 管理端双通道里"角色通道"要求的角色码。 */
    private static final String ADMIN_ROLE = "ADMIN";

    private static final Logger log = LoggerFactory.getLogger(GraphAdminController.class);

    private final GraphBulkLoadService bulkLoadService;
    private final DemoDataGenerator demoDataGenerator;
    private final GraphObservedAtBackfillService backfillService;
    private final EventKeyReplayService replayService;
    private final GraphProperties props;
    private final com.campus.graph.service.TenantOverviewService tenantOverviewService;
    private final com.campus.graph.service.TenantGuardService tenantGuardService;
    private final com.campus.graph.service.GraphNodeCatalogService nodeCatalogService;
    private final ReplayLinkageService replayLinkage;
    private final TenantUsageService tenantUsageService;
    private final com.campus.graph.service.SceneDemoGenerator sceneDemoGenerator;
    private final com.campus.graph.engine.GraphSceneTypes sceneTypes;

    public GraphAdminController(GraphBulkLoadService bulkLoadService,
                                DemoDataGenerator demoDataGenerator,
                                GraphObservedAtBackfillService backfillService,
                                EventKeyReplayService replayService,
                                GraphProperties props,
                                com.campus.graph.service.TenantOverviewService tenantOverviewService,
                                com.campus.graph.service.TenantGuardService tenantGuardService,
                                com.campus.graph.service.GraphNodeCatalogService nodeCatalogService,
                                ReplayLinkageService replayLinkage,
                                TenantUsageService tenantUsageService,
                                com.campus.graph.service.SceneDemoGenerator sceneDemoGenerator,
                                com.campus.graph.engine.GraphSceneTypes sceneTypes) {
        this.sceneDemoGenerator = sceneDemoGenerator;
        this.sceneTypes = sceneTypes;
        this.bulkLoadService = bulkLoadService;
        this.demoDataGenerator = demoDataGenerator;
        this.backfillService = backfillService;
        this.replayService = replayService;
        this.props = props;
        this.tenantOverviewService = tenantOverviewService;
        this.tenantGuardService = tenantGuardService;
        this.nodeCatalogService = nodeCatalogService;
        this.replayLinkage = replayLinkage;
        this.tenantUsageService = tenantUsageService;
    }

    /**
     * 节点目录分页（只读），供 ai-service 回填语义向量时取节点清单。
     *
     * <p>鉴权走 {@link #check} 的双通道而不是 {@code checkPlatformOnly}：它只返回<b>当前租户</b>
     * 的节点（{@code loadSnapshot} 内部按租户过滤），本租户管理员读取自己的节点是合理动作，
     * 与灌图、迁移同档。跨租户才需要内部令牌独占。
     *
     * <p>只读：不写图、不写审计。放在 {@code /api/graph/admin/**} 下是因为网关那条
     * {@code internalOnly} 规则已经覆盖这个前缀，新开一个不需要鉴权的只读路径等于绕过它。
     */
    @org.springframework.web.bind.annotation.GetMapping("/node-catalog")
    public R<Map<String, Object>> nodeCatalog(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles,
            @RequestParam(required = false) String nodeType,
            @RequestParam(required = false, defaultValue = "1") int page,
            @RequestParam(required = false, defaultValue = "500") int size) {
        check(token, userRoles);
        return R.ok(nodeCatalogService.page(nodeType, page, size));
    }

    /**
     * 节点规模与按类型分布（只读）。回填前后各取一次，核对"写进去的条数 = 图里的节点数"。
     *
     * <p>为什么不复用 {@code /api/graph/overview}：那个是 G6 展示口径，且不带
     * {@code snapshotTruncated}。回填核对必须知道快照有没有被 max-nodes 截断，
     * 否则会把截断当成全量。
     */
    @org.springframework.web.bind.annotation.GetMapping("/node-catalog/stats")
    public R<Map<String, Object>> nodeCatalogStats(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles) {
        check(token, userRoles);
        return R.ok(nodeCatalogService.stats());
    }

    /**
     * 跨租户运营看板（第七轮 K-06）：平台方只读查看各租户图规模聚合。
     *
     * <p>路径在 {@code /api/graph/admin/tenants/**} 下，第四轮 t12 落的网关
     * {@code internalOnly} 规则已覆盖 {@code /api/graph/admin/**}，无需再加规则。
     *
     * <p>鉴权用 {@link #checkPlatformOnly}：只认内部令牌，ADMIN 角色也拒。
     * 见该方法注释——ADMIN 是业务角色，跨租户是平台运维权限。
     *
     * @param tenantIds 目标租户，可重复传也可逗号分隔；为空只查 default
     */
    @org.springframework.web.bind.annotation.GetMapping("/tenants/overview")
    public R<Map<String, Object>> tenantOverview(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestParam(required = false) List<String> tenantIds) {
        checkPlatformOnly(token);
        return R.ok(tenantOverviewService.overview(tenantIds, "internal-token"));
    }

    /**
     * 名单与配额的运维视图（§104 E3-6）。
     *
     * <p>与 {@code /tenants/overview} 一样只认内部令牌：返回里有全平台租户的配置，
     * 业务 ADMIN 不该看到别的租户的上限。只读，不提供改名接口（见 {@code TenantGuardService}）。
     */
    @org.springframework.web.bind.annotation.GetMapping("/tenants/guards")
    public R<Map<String, Object>> tenantGuards(
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        checkPlatformOnly(token);
        return R.ok(tenantGuardService.snapshot());
    }

    /**
     * 事件回放（契约 §4.13）。
     *
     * <p>dry-run 也校验内部令牌：预演要读全窗口的事件日志，且与 apply 只差一个参数，
     * 按路径分权比按参数分权安全——一次参数写错就不该有权限直接写图。
     *
     * <p>会不会二次写图：dry-run 不会；apply 重放 APPLIED 或未超时 PENDING 不会；
     * 只有卡死 PENDING 会，而那与进程崩溃后的自动恢复是同一条路径。
     */
    /**
     * 单租户的生效配额（运维核对用），与 guards 的分租户快照同口径。
     */
    @org.springframework.web.bind.annotation.GetMapping("/tenants/{tenantId}/quota")
    public R<Map<String, Object>> tenantQuota(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @org.springframework.web.bind.annotation.PathVariable String tenantId) {
        checkPlatformOnly(token);
        Map<String, Object> out = new LinkedHashMap<>(tenantGuardService.quotaOf(tenantId));
        out.put("tenant", tenantId);
        // 这里只给「上限」：用量走 /tenants/{tenantId}/usage（TenantUsageService）。
        // 在同一个接口里塞一个可能为 null 的用量字段，读的人会以为「null = 0 个任务」。
        return R.ok(out);
    }

    /**
     * 单租户用量（§4.18）：当前占了多少节点与任务。
     *
     * <p>与 {@code /tenants/{tenantId}/quota} 对称：那个给<b>上限</b>（最多能用多少，是配置），
     * 这个给<b>用量</b>（当前占了多少，随业务变化）。两个接口分开是因为混在一起时，
     * 字段名稍有歧义就会被读反——前端把用量当上限画进度条，或者把上限当已用量告警。
     *
     * <p>鉴权同 quota：只认内部令牌。用量能反推业务规模，业务 ADMIN 不该看到别的租户的。
     */
    @org.springframework.web.bind.annotation.GetMapping("/tenants/{tenantId}/usage")
    public R<Map<String, Object>> tenantUsage(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @org.springframework.web.bind.annotation.PathVariable String tenantId,
            @RequestParam(required = false, defaultValue = "false") boolean withQuota) {
        checkPlatformOnly(token);
        // withQuota 是可选的便利视图：运维核对"用了 80 / 上限 100"时不必调两次接口。
        // 默认 false，保持"用量接口只给用量"的单一职责。
        return R.ok(withQuota
                ? tenantUsageService.usageWithQuota(tenantId)
                : tenantUsageService.usageOf(tenantId));
    }

    /**
     * 事件回放（契约 §4.13），带三个可选联动参数。
     *
     * <p>三个参数默认 false，行为与改造前完全一致——默认开会让既有调用方的行为
     * 静默变化，这类「升级后行为变了」最难查。
     *
     * <p>互斥校验 {@code dry-run + recomputeAfter}：预演不写图，重算出来的结果与预演无关。
     * 允许它通过等于给调用方一个「我预演了一下，顺便把告警重算了」的错觉——
     * 预演期间什么都没写，重算读到的是重放前的数据，结论与预演对不上。
     */
    /** 回放稳定性验收：同窗口连跑两次 dry-run，比对 stateHash 是否一致。 */
    @PostMapping("/replay/verify-stable")
    public R<Map<String, Object>> replayVerifyStable(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestParam(required = false) String sceneId,
            @RequestParam String from,
            @RequestParam String to,
            @RequestParam(required = false) List<String> eventTypes,
            @RequestParam(required = false) List<String> statuses,
            @RequestParam(required = false) Integer limit) {
        check(token, null);
        return R.ok(replayService.verifyStable(sceneId, from, to, eventTypes, statuses, limit));
    }

    @PostMapping("/replay")
    public R<Map<String, Object>> replay(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles,
            @RequestHeader(value = "X-User-Id", required = false) String operator,
            @org.springframework.web.bind.annotation.RequestBody Map<String, Object> body) {
        check(token, userRoles);
        ReplayRequest request = ReplayRequest.fromBody(body);
        replayService.checkScene(request.sceneId());

        // 互斥先于任何副作用：位置源校验、重放、入队、重算都不能在参数非法时发生
        String mode = request.mode() == null || request.mode().isBlank()
                ? "dry-run" : request.mode().trim();
        if (request.recomputeAfter() && "dry-run".equalsIgnoreCase(mode)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "dry-run 与 recomputeAfter 互斥：预演不写图，重算结果与预演无关；"
                            + "要做重算请用 mode=apply");
        }

        Map<String, Object> linkage = new LinkedHashMap<>();
        // 位置源校验必须发生在重放之前：事后补意味着图已经写了一半，两份数据的先后无法解释
        if (request.bindPositionSource()) {
            linkage.put("positionSource", replayLinkage.checkPositionSource());
        }

        Map<String, Object> out = replayService.replay(
                request.sceneId(), request.from(), request.to(),
                request.eventTypes(), request.statuses(), request.mode(), request.limit(), operator);

        if (request.bindAlertStore()) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = (List<Map<String, Object>>) out.get("items");
            linkage.put("alertStore", replayLinkage.bindAlertStore(items == null ? List.of() : items));
        }
        if (request.recomputeAfter()) {
            linkage.put("recompute", replayLinkage.recomputeAfter(
                    request.sceneId(),
                    parseInstantOrNull(request.from()), parseInstantOrNull(request.to())));
        }
        if (!linkage.isEmpty()) {
            // 只在开了联动时才回这个字段：既有调用方拿到的响应体一个字节都不变
            out.put("linkage", linkage);
        }
        return R.ok(out);
    }

    private static java.time.Instant parseInstantOrNull(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return java.time.OffsetDateTime.parse(text).toInstant();
        } catch (RuntimeException e) {
            try {
                return java.time.Instant.parse(text);
            } catch (RuntimeException ignored) {
                return null;
            }
        }
    }

    /**
     * 把指定的 FAILED 事件解锁为 PENDING（K-01 确认）。
     *
     * <p>为什么要单独一个动作、不让回放"顺手修"：解锁是对写侧状态机的显式扩权，
     * 必须由人明确表达"我要修这条"。合进回放会让"跑一次预演"和"改了一条状态"变成同一次点击。
     */
    @PostMapping("/reset-failed")
    public R<Map<String, Object>> resetFailed(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles,
            @RequestHeader(value = "X-User-Id", required = false) String operator,
            @RequestParam String eventKey) {
        check(token, userRoles);
        return R.ok(replayService.resetFailed(eventKey, operator));
    }

    private static String asText(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        return value == null ? null : String.valueOf(value);
    }

    @SuppressWarnings("unchecked")
    private static java.util.List<String> asList(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value instanceof java.util.List<?> list) {
            java.util.List<String> out = new java.util.ArrayList<>();
            for (Object item : list) {
                if (item != null) {
                    out.add(String.valueOf(item));
                }
            }
            return out;
        }
        if (value instanceof String text && !text.isBlank()) {
            return java.util.Arrays.stream(text.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).toList();
        }
        return java.util.List.of();
    }

    private static Integer asInt(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * 存量节点属性补写观测时间标记（R-02 确认的迁移动作，内部接口）。
     *
     * <p>为什么要显式触发而不是启动时自动跑：迁移会写全图属性，生产上必须能选时机、
     * 能重复执行、能看结果条数。幂等由服务层保证，重复调用只补缺失的那部分。
     *
     * @param observedAt 基准观测时刻，缺省用 2026-01-01（早于全部存量业务时间）
     */
    @PostMapping("/backfill-observed-at")
    public R<Map<String, Object>> backfillObservedAt(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles,
            @RequestParam(required = false) String observedAt,
            @RequestParam(required = false, defaultValue = "0") int maxNodes) {
        check(token, userRoles);
        return R.ok(backfillService.backfill(observedAt, Math.max(0, maxNodes)));
    }

    /**
     * 一键灌演示图（固定种子，可复现）。
     *
     * <p>{@code scene} 缺省时走 campus 那套固定结构（学生-课程-社团）；
     * 显式传场景 id 时按该场景的实体/关系定义生成——切到 service-dispatch 或
     * service-errand 后，campus 的字段对不上，只能走这条通用路径，
     * 否则接单页切过去永远是空图。
     */
    @PostMapping("/demo")
    public R<Map<String, Object>> loadDemo(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles,
            @RequestParam(required = false, defaultValue = "800") int studentCount,
            @RequestParam(required = false) String scene,
            /* source=annotated 时读 config/engine/demo/<scene>-annotated.demo.json，
             * 默认仍走随机生成器。为什么加这个开关而不是替换默认：
             * 随机数据适合「有没有数据」的冒烟，标注数据适合「算得对不对」的验证，
             * 两者用途不同，混成一个会让排查时分不清是哪一种。 */
            @RequestParam(required = false, defaultValue = "generated") String source,
            /* 每个实体类型的节点数。不传时用生成器的默认值（20）。
             * 想按总量控制就用 total 参数，两者只生效一个：perType 优先。 */
            @RequestParam(required = false) Integer perType,
            /* 目标总节点数。按当前场景的实体类型数换算成每类型数量，
             * 换算结果向下取整并至少为 1——「300 个」这种数除以 5 类正好，
             * 但除以 7 类会有余数，宁可少给也不编造超出请求的量。 */
            @RequestParam(required = false) Integer total) {
        check(token, userRoles);
        int n = Math.max(20, Math.min(20000, studentCount));
        if (scene != null && !scene.isBlank()) {
            // 按场景生成：实体与关系全部从配置读，代码里没有业务域字面量
            SceneRegistry reg = sceneTypes.registryOrNull();
            if (reg == null) {
                throw new BizException(ErrorCode.GRAPH_NOT_READY, "场景配置未加载，无法按场景灌图");
            }
            com.campus.graph.engine.SceneModel model = reg.active();
            /* 允许灌入「当前场景」的数据，也允许灌入「已叠加进当前场景的包」的数据。
             *
             * <p>为什么后一种是必需的：campus 通过 compose 自带接单能力后，
             * 接单的 Requester/Worker 实体已经属于 campus 这个场景了。
             * 若仍然要求「先切到 service-dispatch 才能灌接单数据」，就等于
             * 用户必须先切场景、灌完再切回来——叠加就白做了。
             *
             * <p>安全性没有放松：能灌的仍然只有「当前模型里真实存在的包」，
             * 随便传一个未叠加的场景 id 照样被拒。 */
            boolean isActive = scene.equals(model.sceneId());
            boolean isComposed = model.composedFrom().contains(scene);
            if (!isActive && !isComposed) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "当前生效场景是 " + model.sceneId()
                                + (model.composedFrom().isEmpty() ? "" : "（已叠加 " + model.composedFrom() + "）")
                                + "，与请求的 " + scene + " 不一致；先切场景或叠加该包再灌图");
            }
            boolean annotated = "annotated".equalsIgnoreCase(source);
            log.info("开始按场景灌入演示数据 scene={} source={}", scene, annotated ? "annotated" : "generated");
            Map<String, Object> stat;
            Map<String, Object> out;
            if (annotated) {
                AnnotatedDemoLoader loader = new AnnotatedDemoLoader(
                        java.nio.file.Path.of("config", "engine", "demo"));
                stat = bulkLoadService.importDataset(loader.load(model));
                out = new LinkedHashMap<>(stat);
                out.put("scene", scene);
                out.put("source", "annotated");
                out.put("note", "标注数据：关系与排班结构显式写死，可验证页面算出的密度与冲突");
            } else {
                int types = Math.max(1, model.entities().size());
                int per = perType != null ? perType
                        : (total != null ? Math.max(1, total / types) : 20);
                stat = bulkLoadService.importDataset(sceneDemoGenerator.generate(model, per));
                out = new LinkedHashMap<>(stat);
                out.put("scene", scene);
                out.put("source", "generated");
                out.put("perType", per);
                out.put("entityTypes", types);
                out.put("seed", com.campus.graph.service.SceneDemoGenerator.SEED);
            }
            return R.ok(out);
        }
        log.info("开始灌入演示图 studentCount={}", n);
        Map<String, Object> stat = bulkLoadService.importDataset(demoDataGenerator.generate(n));
        Map<String, Object> out = new LinkedHashMap<>(stat);
        out.put("studentCount", n);
        out.put("seed", DemoDataGenerator.SEED);
        return R.ok(out);
    }

    /** 导入一整套结构化数据（Spark 导出后运维补数用） */
    @PostMapping("/import")
    public R<Map<String, Object>> importDataset(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles,
            @org.springframework.web.bind.annotation.RequestBody GraphDataset dataset) {
        check(token, userRoles);
        return R.ok(bulkLoadService.importDataset(dataset));
    }

    /** 清空图（演示前重置用）；仅允许在 memory/neo4j 上执行，需确认参数 */
    @PostMapping("/clear")
    public R<Map<String, Object>> clear(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles,
            @RequestParam String confirm) {
        check(token, userRoles);
        if (!"YES".equals(confirm)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "清空图需要 confirm=YES");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        int removedNodes = 0;
        int removedEdges = 0;
        // 只删业务节点，不动约束：按类型逐个删除，边随节点 DETACH 一起清理
        for (NodeType type : NodeType.values()) {
            removedEdges += bulkLoadService.purgeType(type);
            removedNodes++;
        }
        out.put("purgedTypes", removedNodes);
        out.put("purgedEdges", removedEdges);
        /* 报「实际在用哪种存储」：lite 档是内存图，full 档才是 Neo4j。
         * 之前这里读 props.getNeo4j().getUri()，内存档也显示 bolt:// 地址，
         * 排查时会以为连的是 Neo4j。控制器不持有 GraphStore，
         * 因此按 props 判：配了 neo4j 且非空 uri 才算 full 档。 */
        String neoUri = props == null || props.getNeo4j() == null ? null : props.getNeo4j().getUri();
        out.put("store", neoUri == null || neoUri.isBlank() ? "memory" : neoUri);
        return R.ok(out);
    }

    /**
     * 管理端第二道防线：内部令牌或 ADMIN 角色双通道。
     *
     * <p>为什么要两道：网关那条规则走 Nacos 热更新，一次配置回滚就能把它打开；
     * 控制器里的是代码硬约束，改它必须发版。少一道，泄口只需要一次误操作。
     *
     * <p>为什么接受 ADMIN：只认内部令牌会把运维自己关在门外，用管理员账号手工触发迁移会全部失败，
     * 现场只能改代码或临时配令牌。但也不放开到"登录即可"——普通用户不在通道内。
     *
     * <p>X-User-Roles 由网关注入并会被网关清空重写（{@code applyIdentityHeaders}），
     * 客户端自己伪造该头无效。
     */
    private void check(String token, String userRoles) {
        if (hasAdminRole(userRoles)) {
            return;
        }
        if (token == null || !token.equals(props.getSync().getInternalToken())) {
            throw new BizException(ErrorCode.INTERNAL_TOKEN_INVALID);
        }
    }

    /**
     * 跨租户入口的鉴权：<b>只认内部令牌，ADMIN 角色也拒</b>。
     *
     * <p>为什么不复用 {@link #check}：那个是"内部令牌或 ADMIN"的双通道，因为单租户运维
     * 动作（灌图、迁移、清空）由本租户管理员操作合理。跨租户不同——ADMIN 是业务角色，
     * 让它跨租户就等于把"某个客户的管理员"变成"所有客户的管理员"。这两件事必须用
     * 两个方法表达，不能靠一个 boolean 参数切换语义：参数一忘就变成越权。
     */
    private void checkPlatformOnly(String token) {
        String expected = props.getSync().getInternalToken();
        if (expected == null || expected.isBlank()) {
            // 未配置令牌时一律拒绝，与网关侧同一口径：没配不等于放行
            throw new BizException(ErrorCode.INTERNAL_TOKEN_INVALID);
        }
        if (token == null || !token.equals(expected)) {
            throw new BizException(ErrorCode.INTERNAL_TOKEN_INVALID);
        }
    }

    /** 角色头是逗号分隔的角色码，按词元比对，不做子串匹配（避免 "SUPERADMIN" 之类被误判）。 */
    private static boolean hasAdminRole(String userRoles) {
        if (userRoles == null || userRoles.isBlank()) {
            return false;
        }
        for (String role : userRoles.split(",")) {
            if (ADMIN_ROLE.equals(role.trim())) {
                return true;
            }
        }
        return false;
    }
}
