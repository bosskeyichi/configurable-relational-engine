package com.campus.graph.controller;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.common.R;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.engine.SceneConfigLoader;
import com.campus.graph.engine.SceneConfigException;
import com.campus.graph.engine.ScenePrivacy;
import com.campus.graph.engine.SceneModel;
import com.campus.graph.engine.SceneRegistry;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.dto.SceneModelView;
import com.campus.graph.service.SceneModelService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 场景配置接口：查看当前场景、列出可用场景、热切换与回滚。
 *
 * <p>权限：与图同步接口同一把内部令牌。切场景会改变整个服务的类型解释口径，
 * 不是普通业务操作，不能对前端开放。
 *
 * <p>为什么需要它：换业务域时如果只能改配置重启，就退回成了"发版换场景"，
 * 配置驱动也就没意义。热切换与回滚都写审计，多租户下可按记录追责。
 */
@RestController
@RequestMapping("/api/graph/scene")
public class SceneController {

    private static final Logger log = LoggerFactory.getLogger(SceneController.class);

    private final GraphSceneTypes sceneTypes;
    private final GraphProperties props;
    private final SceneModelService sceneModelService;
    /**
     * 节点目录：只用来给每个实体类型取一个真实业务主键做「中心 ID 示例」。
     *
     * <p>允许为 null：单测直接 new 本类时不装配存储，此时示例字段整体不出现，
     * 由前端提示手填。为 null 就抛错会让「配置能不能读」与「图里有没有数据」
     * 这两件事绑在一起——前者是部署问题，后者是数据问题。
     */
    private final com.campus.graph.service.GraphNodeCatalogService nodeCatalogService;

    public SceneController(GraphSceneTypes sceneTypes, GraphProperties props,
                           SceneModelService sceneModelService) {
        this(sceneTypes, props, sceneModelService, null);
    }

    /* 两个构造器必须显式标 @Autowired：Spring 只在「唯一构造器」时自动推断，
     * 多一个候选就会在启动期报 No default constructor / 无法选择构造器，
     * 表现是整个上下文加载失败——所有 @SpringBootTest 一起红，看不出根因在这里。 */
    @org.springframework.beans.factory.annotation.Autowired
    public SceneController(GraphSceneTypes sceneTypes, GraphProperties props,
                           SceneModelService sceneModelService,
                           com.campus.graph.service.GraphNodeCatalogService nodeCatalogService) {
        this.sceneTypes = sceneTypes;
        this.props = props;
        this.sceneModelService = sceneModelService;
        this.nodeCatalogService = nodeCatalogService;
    }

    /**
     * 场景模型快照：画像权重 / 规则名 / 术语表（第九轮候选10）。
     *
     * <p>为什么不复用 {@code /current}：那个接口是给前端看的场景摘要（节点数、版本、隐私开关），
     * 字段口径按"人看"设计。九个服务要的是稳定可消费的配置快照，混在一个接口里，
     * 任何一方加字段都会牵动另一方。分成两个接口，各自演进。
     *
     * <p>只读，登录即可访问：内容全是配置元数据（权重、规则名、术语），不含任何业务数据。
     * 配置不可用时回落硬编码并标 {@code degraded=true}，不返回错误。
     */
    @GetMapping("/model")
    public R<SceneModelView> model(@RequestParam(required = false) String fields,
                                 @org.springframework.web.bind.annotation.RequestHeader(
                                         value = "X-User-Scene", required = false) String boundScene) {
        try {
            return R.ok(sceneModelService.snapshot(fields, boundScene));
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, e.getMessage());
        }
    }

    /** 当前场景摘要。未加载配置时回落枚举基线并标 {@code degraded=true}，不假装有配置。 */
    /**
     * 无参重载：单测与内部调用入口，等价于「调用方没有声明场景」，走全局激活场景。
     *
     * <p>加参数后旧调用点（{@code SceneControllerSampleIdTest} /
     * {@code SceneControllerContractTest} 共 6 处）会编译失败；保留这个重载
     * 让既有契约不变，同时业务端点仍支持按账号场景返回。
     */
    public R<Map<String, Object>> current() {
        return current(null);
    }

    @GetMapping("/current")
    public R<Map<String, Object>> current(
            @org.springframework.web.bind.annotation.RequestHeader(
                    value = "X-User-Scene", required = false) String boundScene) {
        SceneRegistry registry = sceneTypes.registryOrNull();
        if (registry == null) {
            return R.ok(enumBaseline());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        SceneModel scene = registry.active();
        /* 账号绑定了场景时，摘要必须是它自己的场景。
         *
         * 前端拿这个接口渲染菜单、persona（学生端/员工端/医护端）、页面术语与
         * 页面能力。原来一律返回全局激活场景，员工账号会拿到 campus：
         * 菜单显示「学生端」、大屏标题写「院系分布」、热力图轴叫「组1」——
         * 数据接口按账号场景过滤是对的，界面语言却是别人的域。
         *
         * 管理员没有绑定（网关不注入该头），仍看全局激活场景。 */
        if (boundScene != null && !boundScene.isBlank() && !boundScene.equals(scene.sceneId())) {
            try {
                SceneModel own = registry.loader().load(registry.tenantId(), boundScene);
                if (own != null && own.entities() != null && !own.entities().isEmpty()) {
                    scene = own;
                }
            } catch (Exception ignored) {
                // 账号场景配置不可用时保持全局，至少页面能开
            }
        }
        out.put("source", "config");
        out.put("sceneId", scene.sceneId());
        out.put("name", scene.name());
        out.put("version", scene.version());
        out.put("status", scene.status());
        out.put("tenantId", scene.tenantId());
        /* 能力清单：前端据此判断「这一页在这个场景能不能用」。
         *
         * 为什么不让前端查事件列表自己算：/scene/model 是给运维看的配置快照，
         * 字段按「人读」设计，不含 eventTypes。前端要判能力就得再拉一个接口、
         * 再理解一遍事件命名规则，等于把引擎的语义泄漏到界面层。
         * 场景能力叠加后这件事更容易出错——跑腿事件现在同时属于
         * campus 与 service-errand，按 id 判场景的写法必然误判。 */
        java.util.List<String> abilities = new java.util.ArrayList<>();
        if (scene.eventByKey("ERRAND_PUBLISHED").isPresent()
                && scene.eventByKey("ERRAND_ACCEPTED").isPresent()) {
            abilities.add("errand");
        }
        if (scene.eventByKey("TASK_PUBLISHED").isPresent()
                && scene.eventByKey("TASK_ACCEPTED").isPresent()) {
            abilities.add("dispatch");
        }
        if (scene.entityByKey("device").isPresent()
                || scene.eventByKey("POSITION_REPORT").isPresent()) {
            abilities.add("location");
        }
        out.put("abilities", abilities);
        out.put("composedFrom", scene.composedFrom());
        /* 界面声明一起下发：前端据此裁剪菜单、换角色端称谓与页面标题。
         * 不下发的话前端只能按 sceneId 硬编码，切到企业场景后
         * 左侧还挂着「我的画像 / 跑腿代办」这些校园功能。 */
        com.campus.graph.engine.UiDef ui = scene.ui();
        if (ui != null && !ui.isEmpty()) {
            java.util.Map<String, Object> uiOut = new java.util.LinkedHashMap<>();
            uiOut.put("personaLabel", ui.personaLabel());
            uiOut.put("personaMe", ui.personaMe());
            uiOut.put("personaPeer", ui.personaPeer());
            uiOut.put("nav", ui.nav());
            uiOut.put("labels", ui.labels());
            /* 能力清单必须一起下发：schema 与场景包里都写了 ui.capabilities，
             * 但这里此前只转 persona/nav/labels，配置在出口处被截断，
             * 行业方案页只能按问题卡标题兜底，切到企业/医院后显示的仍是校园口径。 */
            uiOut.put("capabilities", ui.capabilities());
            out.put("ui", uiOut);
        }
        /* 实体类型清单跟着当前场景下发：图谱页的「节点类型」下拉只能来自配置，
         * 不能用场景 id 硬判。这里与 entityCount 同源，避免界面另拉一份配置后两边漂移。 */
        java.util.List<Map<String, Object>> entityTypes = new java.util.ArrayList<>();
        Map<String, String> sampleIds = sampleBusinessIds();
        for (com.campus.graph.engine.SceneModel.EntityTypeDef e : scene.entities()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", e.key());
            item.put("label", e.label());
            item.put("graphLabel", e.graphLabel());
            /* 中心 ID 示例取自图里真实存在的节点（剥掉 idPrefix 后的业务主键）。
             * 取不到就不给这个字段：拿 label 或 key 冒充编号，用户照着填只会
             * 查到「节点不存在」，而界面看起来像是「已经填好了」。 */
            String sampleId = sampleIds.get(e.graphLabel());
            if (sampleId != null) {
                item.put("sampleId", sampleId);
            }
            entityTypes.add(item);
        }
        out.put("entityTypes", entityTypes);
        out.put("entityCount", scene.entities().size());
        out.put("relationCount", scene.relations().size());
        out.put("eventCount", scene.events().size());
        out.put("metricCount", scene.metrics().size());
        out.put("ruleCount", scene.rules().size());
        out.put("viewCount", scene.views().size());
        out.put("weightSum", scene.weightSum());
        out.put("file", relativeSource(scene.source(), registry));
        // 隐私口径同场景一起下发：前端设置页要展示脱敏方式与共享开关的当前值，
        // 不能让前端去猜配置文件。这里只回配置值，不回任何实体数据。
        SceneModel.PrivacyDef privacy = scene.privacy();
        Map<String, Object> privacyOut = new LinkedHashMap<>();
        privacyOut.put("piiAttributes", privacy.piiAttributes());
        privacyOut.put("mask", privacy.mask());
        privacyOut.put("crossSceneSharing", privacy.crossSceneSharing());
        out.put("privacy", privacyOut);
        return R.ok(out);
    }

    /** 可用场景清单与运行期配置（位置源类型、默认场景）。 */
    @GetMapping("/list")
    public R<Map<String, Object>> list() {
        Map<String, Object> out = new LinkedHashMap<>();
        SceneRegistry registry = sceneTypes.registryOrNull();
        if (registry == null) {
            out.put("scenes", List.of("campus"));
            out.put("source", "enums");
            return R.ok(out);
        }
        SceneConfigLoader loader = registry.loader();
        /* 只列 active 业务域。draft 包是能力包（被 campus 的 compose 叠加），
         * 不进切换下拉框；仍保留 allSceneIds 供运维核对配置全貌。 */
        java.util.List<String> ids = loader.availableBusinessSceneIds(registry.tenantId());
        out.put("scenes", ids);
        /* 每个场景的卡片详情：名称与四类计数全部从配置真实读取，不编造数字。
         * 单包读失败只降级该包（不给字段，前端显示 '-'），不让整个清单 500。 */
        java.util.List<Map<String, Object>> details = new ArrayList<>();
        for (String id : ids) {
            try {
                SceneModel m = loader.load(registry.tenantId(), id);
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("sceneId", m.sceneId());
                d.put("name", m.name());
                d.put("entityCount", m.entities().size());
                d.put("relationCount", m.relations().size());
                d.put("eventCount", m.events().size());
                d.put("ruleCount", m.rules().size());
                details.add(d);
            } catch (RuntimeException e) {
                log.warn("场景清单读取 {} 详情失败：{}", id, e.getMessage());
            }
        }
        out.put("sceneDetails", details);
        out.put("allSceneIds", loader.availableSceneIds(registry.tenantId()));
        out.put("tenantId", registry.tenantId());
        SceneConfigLoader.RuntimeConfig runtime = loader.loadRuntime();
        out.put("defaultScene", runtime.defaultSceneId());
        out.put("positionSourceKind", runtime.positionSourceKind());
        // 只暴露变量名，不读值：密钥不能出现在任何响应里
        out.put("positionSourceKeyEnv", runtime.amapKeyEnv());
        // 隐私扰动状态只报开关与尺度，不报种子：种子能反推噪声
        out.put("privacyPerturb", ScenePrivacy.fromRuntime(runtime).describe());
        out.put("source", "config");
        return R.ok(out);
    }

    /** 切换审计：谁在什么时候把哪个版本换成了哪个版本。 */
    @GetMapping("/audit")
    public R<List<Map<String, Object>>> audit() {
        List<Map<String, Object>> out = new ArrayList<>();
        SceneRegistry registry = sceneTypes.registryOrNull();
        if (registry == null) {
            return R.ok(out);
        }
        for (SceneRegistry.SwitchRecord r : registry.auditTrail()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("at", r.at());
            item.put("action", r.action());
            item.put("fromSceneId", r.fromSceneId());
            item.put("fromVersion", r.fromVersion());
            item.put("toSceneId", r.toSceneId());
            item.put("toVersion", r.toVersion());
            item.put("reason", r.reason());
            out.add(item);
        }
        return R.ok(out);
    }

    /** 热切换。失败保持原场景继续服务，并把失败原因原样返回。 */
    @PostMapping("/switch")
    public R<Map<String, Object>> switchScene(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestParam String sceneId,
            @RequestParam(required = false) String operator,
            @RequestParam(required = false) String reason) {
        check(token);
        SceneRegistry registry = sceneTypes.registryOrNull();
        if (registry == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "未加载场景配置，切换不可用");
        }
        try {
            SceneRegistry.SwitchOutcome outcome = registry.switchScene(sceneId, operator, reason);
            Map<String, Object> out = summary(outcome.action(), outcome.model());
            // 幂等跳过要说出来：调用方据此判断"是不是真的换了"，不必再查一次当前场景
            out.put("idempotent", outcome.idempotent());
            /* 跨场景切换会清空旧场景的节点（换业务域的本质成本），
             * 把清掉的标签如实返回：调用方据此判断要不要重新灌图，
             * 而不是切换完看着空图猜发生了什么。 */
            List<String> purged = outcome.issues();
            out.put("purgedLabels", purged == null ? List.of() : purged);
            out.put("purged", purged != null && !purged.isEmpty());
            return R.ok(out);
        } catch (SceneConfigException e) {
            log.warn("场景切换失败 sceneId={}：{}", sceneId, e.getMessage());
            throw new BizException(ErrorCode.PARAM_INVALID, "场景切换失败：" + e.getMessage());
        }
    }

    /**
     * 只校验不生效：回答"这份配置现在能不能切"。
     *
     * <p>为什么不复用 {@code /switch}：运维要在不改变线上状态的前提下先看结果，
     * 用切换接口做验证等于拿线上做实验。校验失败也返回 200 + passed=false，
     * 因为"配置有问题"是这次查询的答案，不是查询本身的失败。
     */
    @GetMapping("/verify")
    public R<Map<String, Object>> verify(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestParam String sceneId) {
        check(token);
        SceneRegistry registry = sceneTypes.registryOrNull();
        if (registry == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "未加载场景配置，校验不可用");
        }
        com.campus.graph.engine.SceneValidationReport report = registry.verify(sceneId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tenantId", report.tenantId());
        out.put("sceneId", report.sceneId());
        out.put("passed", report.passed());
        out.put("configDigest", report.configDigest());
        out.put("issues", report.issues());
        return R.ok(out);
    }

    /** 回滚到上一版本。 */
    @PostMapping("/rollback")
    public R<Map<String, Object>> rollback(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestParam(required = false) String operator,
            @RequestParam(required = false) String reason) {
        check(token);
        SceneRegistry registry = sceneTypes.registryOrNull();
        if (registry == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "未加载场景配置，回滚不可用");
        }
        try {
            /* 回滚与切换走同一条清图口径，所以也要把被清的标签如实带回去：
             * 跨场景回滚会清空两边的标签，调用方据此判断要不要重新灌图。 */
            SceneRegistry.SwitchOutcome outcome = registry.rollbackOutcome(operator, reason);
            Map<String, Object> out = summary(outcome.action(), outcome.model());
            List<String> purged = outcome.issues();
            out.put("purgedLabels", purged == null ? List.of() : purged);
            out.put("purged", purged != null && !purged.isEmpty());
            return R.ok(out);
        } catch (SceneConfigException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "回滚失败：" + e.getMessage());
        }
    }

    /**
     * 配置缺失时的枚举基线。
     *
     * <p>为什么降级分支要给全字段而不是一条 note：前端把 {@code entityTypes} 与
     * {@code abilities} 当作「这一页在这个场景能不能用」的唯一判据。少给这两段，
     * 图谱页的节点下拉会退成空白，而调用方分不清「这个场景没有实体」与「配置没读到」——
     * 后者是能修好的部署问题，前者不是。所以给枚举基线，并用 {@code degraded=true} 标出来。
     *
     * <p>实体清单直接取自 {@link com.campus.graph.domain.NodeType} 而不是另写一份字面量：
     * 那份字面量会随枚举增删而漂移，而它恰恰是「配置坏了之后唯一可信的东西」。
     */
    private Map<String, Object> enumBaseline() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", "enums");
        out.put("degraded", true);
        out.put("degradeReason", "未找到场景配置目录，按 campus 枚举运行");
        out.put("sceneId", "campus");
        out.put("name", "campus");
        out.put("version", "baseline");
        out.put("status", "active");
        List<Map<String, Object>> entityTypes = new ArrayList<>();
        for (com.campus.graph.domain.NodeType t : com.campus.graph.domain.NodeType.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            // key 与配置口径一致（student/course/...），用枚举名小写，避免再维护一份映射表
            item.put("key", t.name().toLowerCase(java.util.Locale.ROOT));
            item.put("label", t.getCnName());
            item.put("graphLabel", t.getLabel());
            entityTypes.add(item);
        }
        out.put("entityTypes", entityTypes);
        out.put("entityCount", entityTypes.size());
        out.put("relationCount", 0);
        out.put("eventCount", 0);
        out.put("metricCount", 0);
        out.put("ruleCount", 0);
        out.put("viewCount", 0);
        out.put("weightSum", 0.0d);
        out.put("abilities", List.of());
        out.put("composedFrom", List.of());
        return out;
    }

    /**
     * 配置路径相对化。{@code file} 回答的是「这个场景来自哪个文件」，给界面与排查看，
     * 回绝对路径会把部署目录结构透出去，也与契约里的相对路径示例不符。
     *
     * <p>不在引擎根目录下的路径原样返回：那说明配置指到了别处，抹掉这个事实只会让排查更难。
     */
    private String relativeSource(String source, SceneRegistry registry) {
        if (source == null) {
            return null;
        }
        try {
            java.nio.file.Path base = registry.loader().engineRoot().toAbsolutePath().normalize();
            java.nio.file.Path file = java.nio.file.Path.of(source).toAbsolutePath().normalize();
            if (!file.startsWith(base)) {
                return source;
            }
            return base.relativize(file).toString().replace('\\', '/');
        } catch (RuntimeException e) {
            return source;
        }
    }

    /**
     * 每种实体类型的一个真实业务主键。
     *
     * <p>图库不可用（未装配、连接失败、尚未灌图）时返回空表，不抛错：
     * 场景接口的职责是「这份配置长什么样」，不该因为图里还没数据就整个失败。
     */
    private Map<String, String> sampleBusinessIds() {
        if (nodeCatalogService == null) {
            return Map.of();
        }
        try {
            return nodeCatalogService.sampleBusinessIds();
        } catch (RuntimeException e) {
            log.debug("节点目录不可用，本次不下发中心 ID 示例：{}", e.getMessage());
            return Map.of();
        }
    }

    private Map<String, Object> summary(String action, SceneModel scene) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("action", action);
        out.put("sceneId", scene.sceneId());
        out.put("version", scene.version());
        out.put("tenantId", scene.tenantId());
        return out;
    }

    private void check(String token) {
        if (token == null || !token.equals(props.getSync().getInternalToken())) {
            throw new BizException(ErrorCode.INTERNAL_TOKEN_INVALID);
        }
    }
}
