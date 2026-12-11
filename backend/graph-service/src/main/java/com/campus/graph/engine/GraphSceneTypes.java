package com.campus.graph.engine;

import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RelationType;
import com.campus.graph.domain.RelationTypeRef;
import com.campus.graph.domain.SceneRelationTypeRef;
import com.campus.graph.domain.SceneTypeRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * graph-service 与场景配置之间的装配点。
 *
 * <p>为什么不直接把 NodeType/RelationType 两个枚举删掉：它们被 10 个类引用，且是
 * campus 场景的对账基线。P3 的做法是让内核走配置、枚举降级为"campus 基线适配器"：
 * 启动时校验枚举与 campus 配置逐项一致，不一致就启动失败——这样改配置写错标签
 * 会在启动期暴露，而不是在图里产生一批没人认识的节点。
 *
 * <p>findRoot() 依次尝试若干相对路径，是为了让 mvn 从 services/graph-service 跑、
 * jar 从部署目录跑两种情形都能找到配置；找不到时退回内置 campus 默认值并在日志里
 * 明确告警，不静默降级。
 */
@Component
public class GraphSceneTypes {

    private static final Logger log = LoggerFactory.getLogger(GraphSceneTypes.class);

    private final String configuredRoot;
    private final String configuredScene;
    /**
     * 配额与名单。用 setter 注入而不是构造参数：本类的构造已被 10 处单测直接调用，
     * 加参数等于强迫它们全部改签名；而配额是可选能力（为 null 时不启用）。
     */
    private volatile com.campus.graph.service.TenantQuotaService quotaService;
    /**
     * 按租户分片的注册表。为什么不是单个 SceneRegistry：进程内共享一个注册表时，
     * A 租户切场景会把 B 租户的类型解释口径一起改掉，且不报错。
     */
    private volatile TenantSceneRegistry registries;
    /** 未加载配置时的枚举回退目录：配置缺失只发生在回归场景，不该让调用方各自判断。 */
    private final GraphTypeCatalog enumCatalog = GraphTypeCatalog.ofEnums();
    /**
     * 目录缓存：租户 -> (场景实例, 目录)。场景实例换了才重建，
     * 避免每次查表都从场景模型重建一遍目录（目录构建要遍历全部实体与关系）。
     */
    private final java.util.Map<String, CatalogCache> catalogCache = new java.util.concurrent.ConcurrentHashMap<>();

    public GraphSceneTypes(@Value("${graph.engine.root:}") String configuredRoot,
                           @Value("${graph.engine.scene:campus}") String configuredScene) {
        this.configuredRoot = configuredRoot;
        this.configuredScene = configuredScene;
    }

    /**
     * 清图能力：跨场景热切换时用。
     *
     * <p>这里用 ObjectProvider 而不是直接注入 GraphBulkLoadService：
     * 注入链是 inMemoryGraphStore → graphSceneTypes → graphBulkLoadService → inMemoryGraphStore，
     * 直接注入会形成循环依赖，Spring 启动时抛 BeanCurrentlyInCreationException。
     * ObjectProvider 把解析推迟到真正调用的时刻，此时容器已完整装配。
     *
     * <p>单测直接 new 本类时 provider 为 null，钩子不设，切换会如实标注未清理。
     */
    private org.springframework.beans.factory.ObjectProvider<com.campus.graph.service.GraphBulkLoadService> bulkLoadProvider;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBulkLoadProvider(
            org.springframework.beans.factory.ObjectProvider<com.campus.graph.service.GraphBulkLoadService> p) {
        this.bulkLoadProvider = p;
    }

    /** 容器装配入口；单测直接 new 时不调用，配额判定随之不启用。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setQuotaService(com.campus.graph.service.TenantQuotaService quotaService) {
        this.quotaService = quotaService;
    }

    /** 供装配点取当前配额服务；为 null 表示未启用。 */
    public com.campus.graph.service.TenantQuotaService quotaService() {
        return quotaService;
    }

    @PostConstruct
    public void init() {
        Path root = resolveRoot(configuredRoot);
        if (root == null) {
            log.warn("未找到场景配置目录，graph-service 使用内置 campus 枚举继续运行（仅限回归场景）");
            return;
        }
        SceneConfigLoader loader = new SceneConfigLoader(root, new com.fasterxml.jackson.databind.ObjectMapper(),
                quotaService);
        // 租户由上下文决定，不在这里写死：写死会让多租户部署下所有租户共用 default 的注册表。
        TenantSceneRegistry registry = new TenantSceneRegistry(loader, configuredScene);
        /* 接上清图钩子：跨场景热切换时按 graphLabel 清掉旧场景节点。
         * bulkLoadService 可能还没装配（单测直接 new 本类时不注入），
         * 所以用 optional 注入的字段，为 null 时钩子不设，切换会如实标注未清理。 */
        if (bulkLoadProvider != null) {
            // 延迟到切换那一刻才取 bean，避免启动期循环依赖
            registry.setPurgeHook(labels -> {
                com.campus.graph.service.GraphBulkLoadService svc = bulkLoadProvider.getIfAvailable();
                if (svc != null) {
                    svc.purgeByGraphLabels(labels);
                }
            });
        }
        // 启动期把默认租户先建出来：配置坏了要在启动时失败，而不是等第一个请求进来才暴露
        SceneRegistry reg = registry.forTenant(TenantContext.currentOrDefault());
        this.registries = registry;
        /* 把默认租户的注册表交给静态持有器：DAO 层（算法结果按场景过滤）由 JdbcTemplate
         * 直接装配，拿不到 Spring 注入的 GraphSceneTypes，只能通过这里桥接。 */
        SceneRegistryHolder.set(reg);
        List<String> mismatches = campusMismatches(reg.active());
        if (!mismatches.isEmpty()) {
            throw new IllegalStateException("campus 配置与图枚举不一致：" + String.join("; ", mismatches));
        }
        log.info("场景配置已加载 scene={} version={} 配置根={}",
                reg.active().sceneId(), reg.active().version(), root.toAbsolutePath());
    }

    /**
     * 当前租户的注册表；未加载配置时返回 null，调用方据此走枚举回退路径。
     *
     * <p>按调用时的租户上下文取，不再缓存成字段：注册表是"当前请求的租户"的，
     * 缓存成字段就等于把第一个访问者的租户固定下来。
     */
    public SceneRegistry registryOrNull() {
        TenantSceneRegistry current = registries;
        return current == null ? null : current.forTenant(TenantContext.currentOrDefault());
    }

    /** 分片注册表本体；未加载配置时为 null。运维接口需要跨租户视图时用它。 */
    public TenantSceneRegistry tenantRegistries() {
        return registries;
    }

    /**
     * 当前生效的类型目录。配置缺失时是枚举目录，调用方不必区分两种来源。
     *
     * <p>热切换后必须自愈：调用方（存储层、格式化器）拿到的是同一个 GraphSceneTypes，
     * 若目录缓存不跟着换，切完场景图里还在用旧标签解释数据。
     */
    public GraphTypeCatalog catalog() {
        String tenant = TenantContext.currentOrDefault();
        SceneRegistry reg = registryOrNull();
        if (reg == null) {
            return enumCatalog;
        }
        /* 按「请求所属场景」取目录，不再用全局激活场景。
         *
         * 存储层的 driver() 按请求场景路由（学生请求连 campus 实例），
         * 而这里原来取 reg.active()（全局激活场景，可能是管理员停在的 hospital）。
         * 两处口径不一致时会出现「连的是 campus 图、按 Patient 标签查」：
         * 一条边也查不到，快照为空，推荐/榜单接口统一报 60004「图数据未就绪」——
         * 页面显示「推荐还没生成」，而算法其实早就跑过了。
         *
         * 无请求上下文（定时任务、Kafka 消费）时 shard() 回落到全局激活场景，
         * 行为与改造前一致，不会让批处理任务拿错目录。 */
        String shard = com.campus.graph.config.SceneDbContext.shard();
        SceneModel target;
        try {
            target = reg.loader().load(reg.tenantId(), shard);
        } catch (Exception e) {
            target = reg.active();
        }
        if (target == null) {
            target = reg.active();
        }
        CatalogCache cached = catalogCache.get(tenant);
        if (cached == null || cached.scene() != target) {
            synchronized (this) {
                cached = catalogCache.get(tenant);
                if (cached == null || cached.scene() != target) {
                    cached = new CatalogCache(target, catalogOf(target));
                    catalogCache.put(tenant, cached);
                }
            }
        }
        return cached.catalog();
    }

    /** 某个租户最近一次构建出的类型目录；没有则 null。运维排查"这个租户现在用哪套标签"。 */
    /**
     * 按「指定场景」取类型目录，而不是全局当前场景。
     *
     * <p>账号绑定场景后，它的节点类型合法性必须按自己的场景判断：
     * 医院账号（X-User-Scene=hospital）查 PATIENT，若按全局场景（管理员停在
     * campus）取目录，会被判成「当前场景 campus 不支持节点类型 PATIENT」——
     * 用户看到的是自己的图打不开。三场景图共存后节点本来就在库里，
     * 拒绝查询纯属判据拿错。
     *
     * <p>场景加载失败或参数为空时回落全局目录，不让一次配置读取失败
     * 把整条查询链路打断。
     */
    public GraphTypeCatalog catalogForScene(String sceneId) {
        if (sceneId == null || sceneId.isBlank()) {
            return catalog();
        }
        SceneRegistry reg = registryOrNull();
        if (reg == null) {
            return enumCatalog;
        }
        try {
            SceneModel model = reg.loader().load(reg.tenantId(), sceneId);
            return catalogOf(model);
        } catch (Exception e) {
            return catalog();
        }
    }

    /**
     * 跨场景查类型：先在给定场景目录里找，找不到再遍历全部场景配置。
     *
     * <p>三场景图共存后，节点都在同一个库里；查询接口不该因为「当前激活场景」
     * 是 campus 就把 Employee/Patient 判成非法类型——那会让员工端/医护端
     * 的图谱页报「当前场景 campus 不支持节点类型 Employee」，页面 0 节点 0 关系。
     *
     * <p>数据隔离不靠这里：可见范围由网关注入的 X-User-Scene 在结果与服务层
     * 过滤（GraphResultDao / AlgoService 已按请求者场景取数）。这里只回答
     * 「这个标签在系统的某个场景里是否存在」，存在就给调用方一个可用类型引用。
     *
     * @return 找到的类型；全部场景都没有该标签时返回 null（由调用方报错并列出可选值）
     */
    public com.campus.graph.domain.GraphTypeRef findTypeAnyScene(String label, String preferredScene) {
        if (label == null || label.isBlank()) {
            return null;
        }
        com.campus.graph.domain.GraphTypeCatalog preferred =
                preferredScene == null || preferredScene.isBlank() ? catalog() : catalogForScene(preferredScene);
        var hit = preferred.byLabel(label);
        if (hit.isPresent()) {
            return hit.get();
        }
        SceneRegistry reg = registryOrNull();
        if (reg == null) {
            return null;
        }
        /* 逐个试已知业务场景，而不是 loadAll()：
         * loadAll 依赖配置目录扫描，目录里有非业务定义（如 location-service 的
         * 纯能力包）或扫描失败时会整体返回空/抛错，一个异常就把三场景全挡住。
         * 固定清单逐个 load 的失败域更小，某个场景配置坏了也只影响它自己。 */
        for (String scene : java.util.List.of("campus", "enterprise", "hospital",
                "service-dispatch", "service-errand")) {
            if (scene.equals(preferredScene)) {
                continue;
            }
            try {
                var found = catalogForScene(scene).byLabel(label);
                if (found.isPresent()) {
                    return found.get();
                }
            } catch (Exception ignored) {
                // 单个场景配置不可用不影响其他场景
            }
        }
        return null;
    }

    /**
     * 全部业务场景的节点标签并集。
     *
     * <p>三场景图共存后，{@code loadSnapshot(null, ...)} 会退化成「当前激活场景的标签」，
     * 于是目录服务只统计到 992/1792 个节点：企业 Employee、医院 Patient 全不在
     * byType 里，大屏的「部门分布」因为查不到计数而整块为空。
     *
     * <p>目录接口的语义是「图里有什么」，是运维核对账的入口，必须跨场景。
     */
    public java.util.List<String> allSceneNodeLabels() {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        SceneRegistry reg = registryOrNull();
        if (reg == null) {
            return new java.util.ArrayList<>(catalog().labels());
        }
        for (String scene : java.util.List.of("campus", "enterprise", "hospital",
                "service-dispatch", "service-errand", "location-service")) {
            try {
                catalogForScene(scene).labels().forEach(out::add);
            } catch (Exception ignored) {
                // 单个场景配置不可用不影响其他场景
            }
        }
        return new java.util.ArrayList<>(out);
    }

    /** 全部业务场景的关系类型并集，与 {@link #allSceneNodeLabels()} 配套。 */
    public java.util.List<String> allSceneRelationKeys() {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        SceneRegistry reg = registryOrNull();
        if (reg == null) {
            return new java.util.ArrayList<>(catalog().relationKeys());
        }
        for (String scene : java.util.List.of("campus", "enterprise", "hospital",
                "service-dispatch", "service-errand", "location-service")) {
            try {
                catalogForScene(scene).relationKeys().forEach(out::add);
            } catch (Exception ignored) {
                // 同上
            }
        }
        return new java.util.ArrayList<>(out);
    }

    public GraphTypeCatalog catalogOfTenant(String tenantId) {
        CatalogCache cached = catalogCache.get(tenantId);
        return cached == null ? null : cached.catalog();
    }

    /** 目录缓存项：场景实例用引用相等比较，切换后实例必换，缓存随之失效。 */
    private record CatalogCache(SceneModel scene, GraphTypeCatalog catalog) {
    }

    /** 用场景配置构建类型目录。切换场景后调用方应重新取一份。 */
    public static GraphTypeCatalog catalogOf(SceneModel scene) {
        List<GraphTypeRef> types = new ArrayList<>();
        for (SceneModel.EntityTypeDef e : scene.entities()) {
            types.add(SceneTypeRef.of(e));
        }
        List<RelationTypeRef> rels = new ArrayList<>();
        for (SceneModel.RelationTypeDef r : scene.relations()) {
            rels.add(SceneRelationTypeRef.of(scene, r));
        }
        return new GraphTypeCatalog(scene.sceneId(), types, rels);
    }

    public SceneModel sceneOrNull() {
        SceneRegistry reg = registryOrNull();
        return reg == null ? null : reg.active();
    }

    /** 名字优先级：显式配置 > 环境变量 > 仓库内相对路径。 */
    public static Path resolveRoot(String configured) {
        List<String> candidates = new ArrayList<>();
        if (configured != null && !configured.isBlank()) {
            candidates.add(configured);
        }
        String env = System.getenv("GRAPH_ENGINE_ROOT");
        if (env != null && !env.isBlank()) {
            candidates.add(env);
        }
        candidates.add("config/engine");
        candidates.add("../config/engine");
        candidates.add("../../config/engine");
        candidates.add("../../../config/engine");
        for (String c : candidates) {
            Path p = Path.of(c);
            if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
                return p.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    /** campus 是回归基线：实体标签与关系 key 必须与枚举逐项一致。 */
    /**
     * 校验 campus 配置与 Java 枚举（NodeType/RelationType）是否一致。
     *
     * <p><b>这道校验的边界</b>：它防的是「配置改了、代码里的枚举没跟上」导致的
     * 标签漂移——那种情况下存储层会拿旧标签解释新数据，图里就出现一群无法归属的节点。
     * 所以它只该管<b>本场景自己声明的</b>类型。
     *
     * <p>能力叠加引入后这条边界必须收窄：跑腿包带来的 Errand/Runner 等实体
     * 本来就不在校园枚举里，要求它们也在枚举内，等于禁止任何场景包被叠加——
     * 那是把「一致性校验」做成了「不许扩展」。叠加进来的类型有自己的包负责，
     * 由那个包自己的运行时校验兜底。
     */
    public static List<String> campusMismatches(SceneModel scene) {
        List<String> issues = new ArrayList<>();
        if (!"campus".equals(scene.sceneId())) {
            return issues;
        }
        // 被叠加包声明过的标签不参与本枚举校验：它们不属于这个包的枚举契约
        Set<String> composedLabels = scene.composedGraphLabels();
        Set<String> composedRelationKeys = scene.composedRelationKeys();

        List<String> enumLabels = new ArrayList<>();
        for (NodeType t : NodeType.values()) {
            enumLabels.add(t.getLabel());
        }
        for (String label : enumLabels) {
            if (scene.entityByLabel(label).isEmpty()) {
                issues.add("枚举节点 " + label + " 在配置中缺失");
            }
        }
        for (SceneModel.EntityTypeDef e : scene.entities()) {
            if (!composedLabels.contains(e.graphLabel()) && !enumLabels.contains(e.graphLabel())) {
                issues.add("配置实体 " + e.graphLabel() + " 不在枚举内");
            }
        }
        for (RelationType r : RelationType.values()) {
            if (scene.relationByKey(r.name()).isEmpty()) {
                issues.add("枚举关系 " + r.name() + " 在配置中缺失");
            }
        }
        for (SceneModel.RelationTypeDef r : scene.relations()) {
            if (!composedRelationKeys.contains(r.key()) && RelationType.of(r.key()).isEmpty()) {
                issues.add("配置关系 " + r.key() + " 不在枚举内");
            }
        }
        return issues;
    }

    /**
     * 关系两端是否允许。配置可用时以配置为准（新场景无需改枚举）；
     * 配置缺失时退回枚举定义，保证回归场景行为不变。
     */
    public boolean relationAllows(String relationKey, String fromLabel, String toLabel) {
        SceneModel scene = sceneOrNull();
        if (scene != null) {
            SceneModel.RelationTypeDef rel = scene.relationByKey(relationKey).orElse(null);
            if (rel == null) {
                return false;
            }
            return scene.relationAllows(rel, fromLabel, toLabel);
        }
        RelationType rel = RelationType.of(relationKey).orElse(null);
        if (rel == null) {
            return false;
        }
        NodeType from = NodeType.of(fromLabel).orElse(null);
        NodeType to = NodeType.of(toLabel).orElse(null);
        return from != null && to != null && rel.allows(from, to);
    }
}
