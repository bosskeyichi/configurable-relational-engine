package com.campus.graph.engine;

import com.campus.graph.engine.SceneModel.AttributeDef;
import com.campus.graph.engine.SceneModel.EffectDef;
import com.campus.graph.engine.SceneModel.EntityTypeDef;
import com.campus.graph.engine.SceneModel.EventTypeDef;
import com.campus.graph.engine.SceneModel.LimitsDef;
import com.campus.graph.engine.SceneModel.MetricDef;
import com.campus.graph.engine.SceneModel.PrivacyDef;
import com.campus.graph.engine.SceneModel.RelationTypeDef;
import com.campus.graph.engine.SceneModel.RuleDef;
import com.campus.graph.engine.SceneModel.ViewDef;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 场景配置加载器：把 {@code config/engine/scenes/<sceneId>.json} 读成运行期模型。
 *
 * <p>校验顺序按 docs/通用引擎架构.md §2.5 固定五步，任一步失败抛异常且不产出模型，
 * 调用方保留旧版本继续服务。顺序不能调整：Schema 不过时继续做引用检查只会产出
 * 一堆噪声错误，掩盖真正的第一个问题。
 *
 * <p>租户体现在目录层级而不在文件内容里：{@code tenants/<tenantId>/scenes/<sceneId>.json}
 * 优先，找不到回落 {@code scenes/<sceneId>.json}。同一份场景配置因此可以跨租户复用，
 * diff 里也不会出现每个客户改一遍租户字段的噪音。
 */
public class SceneConfigLoader {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SceneConfigLoader.class);

    private static final String DEFAULT_TENANT = "default";
    private static final int MAX_ISSUES = 20;

    private final Path engineRoot;
    private final ObjectMapper mapper;
    private volatile JsonNode schema;
    /**
     * 配额与名单。为 null 时不启用（回归场景与单测），行为与改造前一致。
     *
     * <p>注入点放在加载器而不是注册表：场景数上限与场景熔断判定的都是"能不能加载"，
     * 由真正执行加载的这一层判断，注册表只负责换引用。
     */
    private final com.campus.graph.service.TenantQuotaService quotaService;

    public SceneConfigLoader(Path engineRoot) {
        this(engineRoot, new ObjectMapper(), null);
    }

    public SceneConfigLoader(Path engineRoot, ObjectMapper mapper) {
        this(engineRoot, mapper, null);
    }

    public SceneConfigLoader(Path engineRoot, ObjectMapper mapper,
                             com.campus.graph.service.TenantQuotaService quotaService) {
        this.engineRoot = engineRoot;
        this.mapper = mapper;
        this.quotaService = quotaService;
    }

    public Path engineRoot() {
        return engineRoot;
    }

    /** 列出某租户可加载的场景 id。租户目录优先级高于公共目录，同名只出现一次。 */
    public List<String> availableSceneIds(String tenantId) {
        Set<String> ids = new LinkedHashSet<>();
        Path tenantDir = tenantScenesDir(tenantId);
        if (Files.isDirectory(tenantDir)) {
            ids.addAll(listJsonIds(tenantDir));
        }
        Path shared = engineRoot.resolve("scenes");
        if (Files.isDirectory(shared)) {
            ids.addAll(listJsonIds(shared));
        }
        return List.copyOf(ids);
    }

    /**
     * 列出可以给用户切换的业务场景：只有 status=active 的包算场景。
     *
     * <p>与 availableSceneIds 分开：draft 包是「能力包」，被 campus 通过 compose 叠加，
     * 它们不是可切换的业务域。把两者混在一个清单里，用户会先从下拉框切到「跑腿代办」，
     * 再发现接单本来就是校园自带能力——这正是配置语义泄漏到界面的典型症状。
     */
    public List<String> availableBusinessSceneIds(String tenantId) {
        List<String> out = new ArrayList<>();
        for (String id : availableSceneIds(tenantId)) {
            Path file = resolveSceneFile(normalizeTenant(tenantId), id);
            if (file == null) {
                continue;
            }
            try {
                JsonNode root = mapper.readTree(Files.readString(file));
                /* 与 load() 同一套 schema 校验：清单接口不能因为某个包写坏就整体 500。
                 * 坏包跳过并记日志，运维能查到，用户仍能看到其余正常场景。 */
                if (!schemaValidator().validate(root).isEmpty()) {
                    log.warn("场景清单跳过校验未通过的包 {}：{}", id, file);
                    continue;
                }
                if ("active".equalsIgnoreCase(root.path("scene").path("status").asText())) {
                    out.add(id);
                }
            } catch (IOException e) {
                log.warn("场景清单跳过读取失败的包 {}：{}", id, e.getMessage());
            }
        }
        return List.copyOf(out);
    }

    /** 加载单个场景。tenantId 为空按 default 处理。 */
    public SceneModel load(String tenantId, String sceneId) {
        String tenant = normalizeTenant(tenantId);
        if (sceneId == null || sceneId.isBlank()) {
            throw new SceneConfigException("sceneId 不能为空");
        }
        // 熔断先于加载：被熔断的场景不该先把配置读进内存再拒
        if (quotaService != null) {
            quotaService.assertSceneAllowed(tenant, sceneId);
        }
        Path file = resolveSceneFile(tenant, sceneId);
        if (file == null) {
            throw new SceneConfigException("找不到场景配置 " + sceneId
                    + "（租户 " + tenant + "，根目录 " + engineRoot.toAbsolutePath() + "）");
        }
        return loadFile(tenant, file);
    }

    public SceneModel loadFile(String tenantId, Path file) {
        String tenant = normalizeTenant(tenantId);
        // 第 1 步：JSON 解析。解析失败直接拒绝，不做容错修补——修补过的配置和原文件不是同一个东西
        String raw;
        JsonNode root;
        try {
            // 只读一次字节：指纹与解析必须来自同一份内容，分两次读会在文件被并发改写时
            // 得出"指纹是新的、内容是旧的"这种无法排查的组合
            raw = Files.readString(file);
            root = mapper.readTree(raw);
        } catch (IOException e) {
            throw new SceneConfigException("解析失败 " + file.getFileName() + "：" + e.getMessage());
        }
        if (root == null || !root.isObject()) {
            throw new SceneConfigException("配置顶层必须是对象：" + file.getFileName());
        }

        List<String> issues = new ArrayList<>();
        // 第 2 步：JSON Schema
        issues.addAll(schemaValidator().validate(root));
        if (!issues.isEmpty()) {
            throw new SceneConfigException("Schema 校验未通过 " + file.getFileName(), limit(issues));
        }

        SceneModel parsed = parse(tenant, file, root, issues);
        // 第 2.5 步：叠加。把 compose.include 里列出的场景包并进来，
        // 必须在校验之前——校验看的是「叠加后的完整模型」，
        // 否则一个靠叠加才完整的事件引用会被误判为悬空引用。
        parsed = applyCompose(tenant, parsed, root, issues);
        // 第 3 步：引用闭合
        checkReferences(parsed, issues);
        // 第 5 步：权重口径
        checkMetricWeights(parsed, issues);
        if (!issues.isEmpty()) {
            throw new SceneConfigException("配置校验未通过 " + file.getFileName(), limit(issues));
        }
        // 指纹在全部校验通过之后才附加：校验不过的模型不该带着一个"看起来可信"的指纹
        return parsed.withConfigDigest(sha256(raw));
    }

    /**
     * 加载某租户全部场景，并做第 4 步冲突检查里的跨场景部分：
     * graphLabel / idPrefix 全局唯一。同库标签撞车会让两类实体混在一起，事后无法拆分。
     */
    public Map<String, SceneModel> loadAll(String tenantId) {
        String tenantForQuota = normalizeTenant(tenantId);
        List<String> candidateIds = availableSceneIds(tenantForQuota);
        // 场景数配额：在真正加载前判，避免把超限的配置全部读进内存再拒
        if (quotaService != null) {
            quotaService.assertSceneCount(tenantForQuota, candidateIds.size());
        }
        Map<String, SceneModel> out = new LinkedHashMap<>();
        List<String> issues = new ArrayList<>();
        Map<String, String> labelOwner = new HashMap<>();
        Map<String, String> prefixOwner = new HashMap<>();
        for (String id : candidateIds) {
            SceneModel model = load(tenantId, id);
            out.put(id, model);
            for (EntityTypeDef e : model.entities()) {
                String prevLabel = labelOwner.putIfAbsent(e.graphLabel(), id);
                if (prevLabel != null) {
                    issues.add("图标签 " + e.graphLabel() + " 同时出现在场景 " + prevLabel + " 与 " + id);
                }
                String prevPrefix = prefixOwner.putIfAbsent(e.idPrefix(), id);
                if (prevPrefix != null) {
                    issues.add("id 前缀 " + e.idPrefix() + " 同时出现在场景 " + prevPrefix + " 与 " + id);
                }
            }
        }
        if (!issues.isEmpty()) {
            throw new SceneConfigException("跨场景冲突", limit(issues));
        }
        return out;
    }

    /** 运行时配置：位置源与默认场景。密钥只写环境变量名，不写值。按当前上下文租户读。 */
    public RuntimeConfig loadRuntime() {
        return loadRuntime(TenantContext.currentOrDefault());
    }

    /**
     * 按指定租户读运行时配置，{@code tenants/<tenantId>/runtime.json} 优先，找不到回落
     * {@code runtime.json}。
     *
     * <p>为什么与场景文件同一条回落链：租户可能只想换位置源（比如某租户用自己的高德配额），
     * 场景配置完全一样。若 runtime 不支持租户覆盖，这类租户就只能复制一份完整配置，
     * 之后主配置改了它就悄悄落后——两份配置分叉比不支持更难维护。
     *
     * <p>整份替换而不是字段级合并：字段级合并会让"租户配置里没写的字段"含义变得含糊
     * （是继承上级，还是表示空？），排查时必须同时打开两份文件对照。整份替换下，
     * 租户目录里的那份就是完整事实。
     */
    public RuntimeConfig loadRuntime(String tenantId) {
        String tenant = normalizeTenant(tenantId);
        Path file = resolveRuntimeFile(tenant);
        if (file == null) {
            return RuntimeConfig.defaults();
        }
        JsonNode root;
        try {
            root = mapper.readTree(Files.readString(file));
        } catch (IOException e) {
            throw new SceneConfigException("解析运行时配置失败：" + e.getMessage());
        }
        // 租户归属跟入参走而不是读文件里的 tenant 字段：文件里的那个字段是"这份配置给谁用"的说明，
        // 而当前请求是哪个租户，只有调用方知道。拿文件字段当运行时租户会把两者混成一个。
        String defaultScene = root.path("defaultScene").asText("campus");
        JsonNode source = root.path("positionSource");
        String kind = normalizePositionSourceKind(source.path("kind").asText("simulate"));
        String keyEnv = source.path("amapKeyEnv").asText("AMAP_KEY");
        if (root.has("positionSource") && !source.has("amapKeyEnv")) {
            throw new SceneConfigException("运行时配置 positionSource 必须声明 amapKeyEnv（只写环境变量名）");
        }
        return new RuntimeConfig(tenant, defaultScene, kind, keyEnv, parsePrivacy(root.path("privacy")));
    }

    /**
     * 隐私扰动配置。默认关闭：开关不写就等价于改造前的输出，避免上线即改变既有数值。
     *
     * <p>为什么参数在解析期就校验：epsilon 写成 0 或负数时噪声尺度会变成无穷大或负数，
     * 结果是所有统计都变 0 或 NaN。这种错如果等到打开开关那天才发现，
     * 线上已经出了一批脏数，所以在加载期直接拒绝。
     */
    private PrivacyConfig parsePrivacy(JsonNode node) {
        if (node == null || node.isMissingNode() || !node.isObject()) {
            return PrivacyConfig.disabled();
        }
        boolean enabled = node.path("enabled").asBoolean(false);
        double epsilon = node.path("epsilon").asDouble(PrivacyConfig.DEFAULT_EPSILON);
        double sensitivity = node.path("sensitivity").asDouble(PrivacyConfig.DEFAULT_SENSITIVITY);
        String maskAction = node.path("maskAction").asText(SensitiveMasker.MASK);
        long seed = node.path("seed").asLong(PrivacyConfig.DEFAULT_SEED);
        if (!(epsilon > 0d) || Double.isInfinite(epsilon)) {
            throw new SceneConfigException("运行时配置 privacy.epsilon 必须是大于 0 的有限数，当前 " + epsilon);
        }
        if (!(sensitivity > 0d) || Double.isInfinite(sensitivity)) {
            throw new SceneConfigException("运行时配置 privacy.sensitivity 必须是大于 0 的有限数，当前 " + sensitivity);
        }
        if (!List.of(SensitiveMasker.MASK, SensitiveMasker.HASH,
                SensitiveMasker.AGGREGATE, SensitiveMasker.NONE).contains(maskAction)) {
            throw new SceneConfigException("运行时配置 privacy.maskAction 只能取 mask/hash/aggregate/none，当前 " + maskAction);
        }
        return new PrivacyConfig(enabled, epsilon, sensitivity, maskAction, seed);
    }

    private SceneModel parse(String tenant, Path file, JsonNode root, List<String> issues) {
        JsonNode scene = root.path("scene");
        List<EntityTypeDef> entities = new ArrayList<>();
        for (JsonNode n : root.path("entityTypes")) {
            entities.add(new EntityTypeDef(
                    n.path("key").asText(), n.path("label").asText(), n.path("graphLabel").asText(),
                    n.path("idPrefix").asText(), textList(n, "businessKey"), textList(n, "attributes")));
        }
        List<RelationTypeDef> relations = new ArrayList<>();
        for (JsonNode n : root.path("relationTypes")) {
            relations.add(new RelationTypeDef(
                    n.path("key").asText(), n.path("label").asText(),
                    SceneModel.asList(n.get("from")), SceneModel.asList(n.get("to")),
                    n.path("directed").asBoolean(true), n.path("temporal").asBoolean(false),
                    n.path("cardinality").asText("many"), textList(n, "attributes"),
                    text(n, "fromRoleField"), text(n, "toRoleField")));
        }
        List<EventTypeDef> events = new ArrayList<>();
        for (JsonNode n : root.path("eventTypes")) {
            List<EffectDef> effects = new ArrayList<>();
            for (JsonNode fx : n.path("effects")) {
                Map<String, String> props = new LinkedHashMap<>();
                JsonNode propNode = fx.get("properties");
                if (propNode != null && propNode.isObject()) {
                    propNode.fields().forEachRemaining(e -> props.put(e.getKey(), e.getValue().asText()));
                }
                effects.add(new EffectDef(
                        fx.path("kind").asText(),
                        text(fx, "relation"), text(fx, "entity"), text(fx, "instance"),
                        text(fx, "key"), text(fx, "metric"), text(fx, "from"), text(fx, "to"),
                        text(fx, "validFrom"), text(fx, "validTo"),
                        text(fx, "value"), text(fx, "observedAt"), Map.copyOf(props)));
            }
            List<String> payloadNames = new ArrayList<>();
            List<SceneModel.PayloadField> payloadFields = new ArrayList<>();
            for (JsonNode p : n.path("payload")) {
                payloadNames.add(p.path("name").asText());
                List<String> values = new ArrayList<>();
                p.path("values").forEach(v -> values.add(v.asText()));
                payloadFields.add(new SceneModel.PayloadField(p.path("name").asText(),
                        p.path("type").asText("string"), List.copyOf(values)));
            }
            String timeField = text(n, "timeField");
            if (timeField != null && !payloadNames.isEmpty() && !payloadNames.contains(pathField(timeField))) {
                issues.add("事件 " + n.path("key").asText() + " 的 timeField 未在 payload 中声明");
            }
            events.add(new EventTypeDef(n.path("key").asText(), n.path("label").asText(), timeField,
                    textList(n, "idempotencyKey"), List.copyOf(effects), SceneModel.orderedSet(payloadNames),
                    List.copyOf(payloadFields)));
        }
        List<AttributeDef> attributes = new ArrayList<>();
        for (JsonNode n : root.path("attributes")) {
            attributes.add(new AttributeDef(n.path("key").asText(), n.path("label").asText(),
                    n.path("valueType").asText(), text(n, "unit"), n.path("aggregation").asText(),
                    n.path("owner").asText(), n.path("pii").asBoolean(false)));
        }
        List<MetricDef> metrics = new ArrayList<>();
        // 派生指标的口径是"输入全部是其它指标"，不是"kind=expression"：
        // kind=expression 只说明算法用表达式写，仍可能是被加权合成的一级指标（如学业分）。
        // 同一次合成里既算一级指标又算派生指标，会让同一份数据被计入两遍。
        Set<String> declaredMetricKeys = new LinkedHashSet<>();
        for (JsonNode n : root.path("metrics")) {
            declaredMetricKeys.add(n.path("key").asText());
        }
        for (JsonNode n : root.path("metrics")) {
            String kind = n.path("kind").asText();
            double weight = n.has("weight") ? n.path("weight").asDouble() : 0d;
            List<String> inputs = textList(n, "inputs");
            boolean derived = !inputs.isEmpty() && declaredMetricKeys.containsAll(inputs);
            // 评分组默认取本场景 id：不同场景包的权重体系天然分开，叠加后不会被误判成一组
            String group = n.path("group").asText(scene.path("id").asText());
            metrics.add(new MetricDef(n.path("key").asText(), n.path("label").asText(), kind,
                    inputs, n.path("expression").asText(), weight, derived && n.has("weight"), group));
        }
        List<RuleDef> rules = new ArrayList<>();
        for (JsonNode n : root.path("rules")) {
            rules.add(new RuleDef(n.path("key").asText(), n.path("label").asText(), n.path("kind").asText(),
                    textList(n, "inputs"), n.path("expression").asText(),
                    n.path("severity").asText("medium"), n.path("cooldownHours").asInt(24)));
        }
        List<ViewDef> views = new ArrayList<>();
        for (JsonNode n : root.path("views")) {
            views.add(new ViewDef(n.path("key").asText(), n.path("label").asText(), n.path("kind").asText(),
                    n.path("entry").asText(), textList(n, "fields")));
        }
        /* 界面声明：哪些页面属于这个业务域、这些页面在这里叫什么。
         * 不配时给中性声明，存量场景（service-dispatch 等）不需要补配置。 */
        UiDef ui = UiDef.empty();
        JsonNode uiNode = root.path("ui");
        if (!uiNode.isMissingNode() && uiNode.isObject()) {
            JsonNode persona = uiNode.path("persona");
            Map<String, String> labels = new LinkedHashMap<>();
            JsonNode labelsNode = uiNode.path("labels");
            if (labelsNode.isObject()) {
                labelsNode.fields().forEachRemaining(e2 -> labels.put(e2.getKey(), e2.getValue().asText()));
            }
            /* capabilities 必须一起解析：schema 里早就声明了 ui.capabilities，
             * 但加载器此前只读 persona/nav/labels，配置里写的能力清单在运行期被丢掉，
             * 行业方案页只能退回按问题卡标题拼文案。 */
            ui = new UiDef(
                    persona.path("label").isMissingNode() ? null : persona.path("label").asText(),
                    persona.path("me").isMissingNode() ? null : persona.path("me").asText(),
                    persona.path("peer").isMissingNode() ? null : persona.path("peer").asText(),
                    textList(uiNode, "nav"),
                    labels,
                    textList(uiNode, "capabilities"));
        }
        JsonNode privacyNode = root.path("privacy");
        PrivacyDef privacy = privacyNode.isMissingNode() ? PrivacyDef.EMPTY : new PrivacyDef(
                textList(privacyNode, "piiAttributes"),
                privacyNode.path("mask").asText("none"),
                privacyNode.path("crossSceneSharing").asBoolean(false));
        JsonNode limitsNode = root.path("limits");
        LimitsDef limits = limitsNode.isMissingNode() ? LimitsDef.EMPTY : new LimitsDef(
                limitsNode.path("maxNodesPerScene").asInt(0),
                limitsNode.path("eventRetentionDays").asInt(0),
                limitsNode.path("queryMaxDepth").asInt(0));

        // 术语表：单层 key -> 中文名。值是对象/数组时直接拒绝，
        // 免得有人把它当 i18n 框架用——那种用法会在半年后变成第二份硬编码
        Map<String, String> terminology = new LinkedHashMap<>();
        JsonNode terminologyNode = root.path("terminology");
        if (terminologyNode.isObject()) {
            terminologyNode.fields().forEachRemaining(entry -> {
                JsonNode value = entry.getValue();
                if (!value.isTextual()) {
                    throw new SceneConfigException("术语表 " + entry.getKey() + " 的值必须是非嵌套字符串");
                }
                terminology.put(entry.getKey(), value.asText());
            });
        }

        Map<String, Boolean> extensions = new LinkedHashMap<>();
        JsonNode extensionNode = root.path("extensions");
        if (extensionNode.isObject()) {
            extensionNode.fields().forEachRemaining(e ->
                    extensions.put(e.getKey(), e.getValue().path("enabled").asBoolean(false)));
        }

        return SceneModel.builder()
                .tenantId(tenant)
                .sceneId(scene.path("id").asText())
                .name(scene.path("name").asText())
                .version(scene.path("version").asText())
                .status(scene.path("status").asText())
                .source(file.toAbsolutePath().toString())
                .entities(List.copyOf(entities))
                .relations(List.copyOf(relations))
                .events(List.copyOf(events))
                .attributes(List.copyOf(attributes))
                .metrics(List.copyOf(metrics))
                .rules(List.copyOf(rules))
                .views(List.copyOf(views))
                .ui(ui)
                .privacy(privacy)
                .limits(limits)
                .extensions(extensions)
                .terminology(terminology)
                .build();
    }

    /**
     * 叠加其他场景包的能力。
     *
     * <p>为什么需要这一层：跑腿、接单这类业务本来就属于校园场景，不该逼用户「切到另一个场景」
     * 才能用。把它们拆成独立场景包是对的（配置可复用、可按需叠加），
     * 但「要用就得切换」是错的——切换的语义是换业务域（校园→医院），不是换功能。
     *
     * <p><b>什么叠、什么不叠</b>——这条边界是这次实现里最容易做错的地方：
     * <ul>
     *   <li><b>叠</b>：实体、关系、事件、属性、规则、术语。这些描述「这个场景能做哪些事」，是可加的；
     *       跑腿需要 Errand/Runner 实体和 ERRAND_* 事件，校园加上它们才有跑腿能力。</li>
     *   <li><b>叠，但要分组</b>：指标。指标是<b>评分口径</b>，每组的权重必须自洽（和为 1）。
     *       直接把三包指标倒进一个列表，权重和会变成 2.4，加载器拒绝；
     *       完全不叠又会让事件/规则引用的指标悬空（TASK_COMPLETED 要 avgFinishMin、
     *       WEAK_GUARANTEE 要 guaranteeStrength）。正确做法是「按来源分量」：
     *       每组保留自己的权重体系，加载器的权重校验也按组判。</li>
     *   <li><b>不叠</b>：视图。视图绑定的是这个场景自己关注的实体子集与布局，
     *       把接单包的视图塞进校园图谱，得到的是一张没有意义的混合图。</li>
     * </ul>
     *
     * <p>合并规则刻意保守，冲突一律报错而不是静默覆盖：
     * <ul>
     *   <li>实体/关系/事件/属性/规则按 key 去重，本包已声明的 key 保留本包定义；</li>
     *   <li>graphLabel 与 idPrefix 全局唯一——撞车会让两类实体在同一个图里混成一堆，事后无法拆分；</li>
     *   <li>同一个 key 在被叠加包之间重复出现时，只保留第一个，并记录命中来源便于排查；</li>
     *   <li>terminology 缺的补上，已有的以本包为准（本包的说法才是这个场景的官方说法）。</li>
     * </ul>
     *
     * <p>不做递归叠加：被 include 的包如果自己也写了 compose，直接报错。
     * 递归会让「最终这个场景到底有哪些能力」变成需要展开整棵树才能回答的问题，
     * 而配置的第一要求是可读。
     */
    private SceneModel applyCompose(String tenant, SceneModel parsed, JsonNode root, List<String> issues) {
        JsonNode compose = root.path("compose");
        if (!compose.isObject()) {
            return parsed;
        }
        List<String> include = new ArrayList<>();
        compose.path("include").forEach(n -> include.add(n.asText()));
        if (include.isEmpty()) {
            issues.add("compose.include 不能为空");
            return parsed;
        }

        List<EntityTypeDef> entities = new ArrayList<>(parsed.entities());
        List<RelationTypeDef> relations = new ArrayList<>(parsed.relations());
        List<EventTypeDef> events = new ArrayList<>(parsed.events());
        List<AttributeDef> attributes = new ArrayList<>(parsed.attributes());
        List<RuleDef> rules = new ArrayList<>(parsed.rules());
        Map<String, String> terminology = new LinkedHashMap<>(parsed.terminology());
        // 指标按来源分量累加，各自保留自己的权重体系；视图不叠
        List<MetricDef> metrics = new ArrayList<>(parsed.metrics());
        List<ViewDef> views = parsed.views();

        Set<String> entityKeys = keySet(entities, EntityTypeDef::key);
        Set<String> entityLabels = new LinkedHashSet<>();
        entities.forEach(x -> entityLabels.add(x.graphLabel()));
        Set<String> idPrefixes = new LinkedHashSet<>();
        entities.forEach(x -> idPrefixes.add(x.idPrefix()));
        Set<String> relationKeys = keySet(relations, RelationTypeDef::key);
        Set<String> eventKeys = keySet(events, EventTypeDef::key);
        Set<String> attrKeys = keySet(attributes, AttributeDef::key);
        Set<String> metricKeys = keySet(metrics, MetricDef::key);
        Set<String> ruleKeys = keySet(rules, RuleDef::key);
        // 记录叠加来源：一致性校验靠它区分「本包声明的」与「借来的」
        Set<String> composedLabels = new LinkedHashSet<>();
        Set<String> composedRelations = new LinkedHashSet<>();

        for (String includedId : include) {
            if (includedId.equals(parsed.sceneId())) {
                issues.add("compose.include 不能包含自己：" + includedId);
                continue;
            }
            Path incFile = resolveSceneFile(tenant, includedId);
            if (incFile == null) {
                issues.add("compose.include 指向不存在的场景包：" + includedId);
                continue;
            }
            JsonNode incRoot;
            try {
                incRoot = mapper.readTree(Files.readString(incFile));
            } catch (IOException e) {
                issues.add("compose.include 读取失败 " + includedId + "：" + e.getMessage());
                continue;
            }
            if (incRoot.path("compose").isObject()) {
                issues.add("被叠加的场景包不能再声明 compose（不做递归叠加）：" + includedId);
                continue;
            }
            SceneModel inc = parse(tenant, incFile, incRoot, issues);

            for (EntityTypeDef x : inc.entities()) {
                if (!entityKeys.add(x.key())) {
                    continue;
                }
                if (!entityLabels.add(x.graphLabel())) {
                    issues.add("叠加 " + includedId + " 时 graphLabel 撞车：" + x.graphLabel());
                    continue;
                }
                if (!idPrefixes.add(x.idPrefix())) {
                    issues.add("叠加 " + includedId + " 时 idPrefix 撞车：" + x.idPrefix());
                    continue;
                }
                entities.add(x);
                composedLabels.add(x.graphLabel());
            }
            for (RelationTypeDef x : inc.relations()) {
                if (relationKeys.add(x.key())) {
                    relations.add(x);
                    composedRelations.add(x.key());
                }
            }
            for (EventTypeDef x : inc.events()) {
                if (eventKeys.add(x.key())) {
                    events.add(x);
                }
            }
            for (AttributeDef x : inc.attributes()) {
                if (attrKeys.add(x.key())) {
                    attributes.add(x);
                }
            }
            for (MetricDef x : inc.metrics()) {
                if (metricKeys.add(x.key())) {
                    metrics.add(x);
                    continue;
                }
                /* 同名指标不能静默去重。
                 * completionRate 在接单包与跑腿包里都叫这个名字，但两边的
                 * 「完成率」口径不同（一个按接单到完成，一个按取件到送达）。
                 * 去重会让后并入的那组权重凭空少一块——实测报的是
                 * 「评分组 service-errand 权重之和 0.4」，而真正原因是
                 * 它的 completionRate/ratingScore 被前面的包占用了。
                 * 这种错必须在配置期点名说清，不能留到运行时算出一个错误的分数。 */
                issues.add("叠加 " + includedId + " 时指标 key 与已有指标重名：" + x.key()
                        + "（指标是评分口径，同名但口径不同的两个指标不能共存，"
                        + "请在配置里改 key 或加 group 区分）");
            }
            for (RuleDef x : inc.rules()) {
                if (ruleKeys.add(x.key())) {
                    rules.add(x);
                }
            }
            inc.terminology().forEach(terminology::putIfAbsent);
        }

        // require 是「叠加必须真的生效」的自证：写了 require 却拿不到，说明 include 名写错
        // 或对方包被改过。这类错误在运行时表现为「某个功能莫名不可用」，很难反查。
        for (JsonNode n : compose.path("require")) {
            String need = n.asText();
            if (!eventKeys.contains(need)) {
                issues.add("compose.require 要求的事件叠加后仍不存在：" + need);
            }
        }

        return SceneModel.builder()
                .tenantId(parsed.tenantId())
                .sceneId(parsed.sceneId())
                .name(parsed.name())
                .version(parsed.version())
                .status(parsed.status())
                .source(parsed.source())
                /* 原始属性声明必须原样带过去：叠加重建时若只带去重后的 attributes()，
                 * 「同名属性挂不同 owner」这条冲突在重建后又会消失，校验等于没做。 */
                .attributes(mergeAttributeDeclarations(parsed, attributes))
                .entities(List.copyOf(entities))
                .relations(List.copyOf(relations))
                .events(List.copyOf(events))
                .attributes(List.copyOf(attributes))
                .metrics(List.copyOf(metrics))
                .rules(List.copyOf(rules))
                .views(List.copyOf(views))
                .privacy(parsed.privacy())
                .limits(parsed.limits())
                .extensions(parsed.extensions())
                .terminology(terminology)
                /* 叠加重建时 ui 必须原样带过去。
                 * 漏了这行的表现：campus 明明配了「学生端 / 跑腿代办」，
                 * 接口返回的 ui 却是空，菜单不裁剪、称谓退回默认；
                 * 而 enterprise / hospital 不带 compose 反而是对的——
                 * 只有叠加场景坏，最难联想到是这里。 */
                .ui(parsed.ui())
                .composed(composedLabels, composedRelations)
                .composedFrom(new LinkedHashSet<>(include))
                .build();
    }

    private static <T> Set<String> keySet(List<T> items, java.util.function.Function<T, String> keyOf) {
        Set<String> out = new LinkedHashSet<>();
        items.forEach(x -> out.add(keyOf.apply(x)));
        return out;
    }

    /** 第 3 步：引用闭合。配置里写了一个不存在的 key，加载期就要断，不能等到运行时静默不生效。 */
    private void checkReferences(SceneModel model, List<String> issues) {
        Set<String> entityKeys = new LinkedHashSet<>();
        for (EntityTypeDef e : model.entities()) {
            if (!entityKeys.add(e.key())) {
                issues.add("实体 key 重复：" + e.key());
            }
        }
        Set<String> attrKeys = new LinkedHashSet<>();
        Map<String, String> attrOwner = new LinkedHashMap<>();
        for (AttributeDef a : model.attributeDeclarations()) {
            String firstOwner = attrOwner.putIfAbsent(a.key(), a.owner());
            if (firstOwner != null && !firstOwner.equals(a.owner())) {
                /* 同名属性挂不同 owner 时，事件按 key 写属性会落到先定义的实体上。
                 * 叠加场景包尤其容易踩：两个包都用 status，一个是任务状态、一个是跑腿状态。 */
                issues.add("属性 key " + a.key() + " 的 owner 冲突：" + firstOwner + " 与 " + a.owner());
            }
            attrKeys.add(a.key());
            if (!entityKeys.contains(a.owner())) {
                issues.add("属性 " + a.key() + " 的 owner 实体不存在：" + a.owner());
            }
        }
        Set<String> metricKeys = new LinkedHashSet<>();
        for (MetricDef m : model.metrics()) {
            if (!metricKeys.add(m.key())) {
                issues.add("指标 key 重复：" + m.key());
            }
        }
        Set<String> inputUniverse = new LinkedHashSet<>(attrKeys);
        inputUniverse.addAll(metricKeys);

        Set<String> relationKeys = new LinkedHashSet<>();
        Map<String, RelationTypeDef> relationByKey = new HashMap<>();
        for (RelationTypeDef r : model.relations()) {
            if (!relationKeys.add(r.key())) {
                issues.add("关系 key 重复：" + r.key());
            }
            relationByKey.put(r.key(), r);
            for (String end : r.from()) {
                if (!entityKeys.contains(end)) {
                    issues.add("关系 " + r.key() + " 的 from 实体不存在：" + end);
                }
            }
            for (String end : r.to()) {
                if (!entityKeys.contains(end)) {
                    issues.add("关系 " + r.key() + " 的 to 实体不存在：" + end);
                }
            }
            for (String attr : r.attributes()) {
                if (!attrKeys.contains(attr)) {
                    issues.add("关系 " + r.key() + " 引用了未声明属性：" + attr);
                }
            }
        }
        for (EntityTypeDef e : model.entities()) {
            for (String attr : e.attributes()) {
                if (!attrKeys.contains(attr)) {
                    issues.add("实体 " + e.key() + " 引用了未声明属性：" + attr);
                }
            }
        }

        Set<String> eventKeys = new LinkedHashSet<>();
        for (EventTypeDef ev : model.events()) {
            if (!eventKeys.add(ev.key())) {
                issues.add("事件 key 重复：" + ev.key());
            }
            for (String keyPath : ev.idempotencyKey()) {
                String field = pathField(keyPath);
                if (!ev.payloadFields().isEmpty() && !ev.payloadFields().contains(field)) {
                    issues.add("事件 " + ev.key() + " 的幂等键字段未在 payload 中声明：" + field);
                }
            }
            for (EffectDef fx : ev.effects()) {
                switch (fx.kind()) {
                    case "relation.upsert", "relation.close" -> {
                        RelationTypeDef rel = relationByKey.get(fx.relation());
                        if (rel == null) {
                            issues.add("事件 " + ev.key() + " 引用了未声明关系：" + fx.relation());
                        }
                        if (!fx.properties().isEmpty()) {
                            for (String propKey : fx.properties().keySet()) {
                                if (!attrKeys.contains(propKey)) {
                                    issues.add("事件 " + ev.key() + " 的关系属性未声明：" + propKey);
                                }
                            }
                        }
                        boolean missingEndpoint = fx.from() == null || fx.to() == null;
                        if (missingEndpoint) {
                            issues.add("事件 " + ev.key() + " 的关系作用缺少 from/to");
                        }
                        if (fx.closeWithoutEnd()) {
                            issues.add("事件 " + ev.key() + " 的 relation.close 缺少 validTo");
                        }
                    }
                    case "attribute.set", "attribute.delta" -> {
                        if (fx.entity() == null || !entityKeys.contains(fx.entity())) {
                            issues.add("事件 " + ev.key() + " 的属性作用实体不存在：" + fx.entity());
                        }
                        if (!attrKeys.contains(fx.key())) {
                            issues.add("事件 " + ev.key() + " 引用了未声明属性：" + fx.key());
                        }
                        // instance 是硬约束：只说改哪类实体、不说改哪一个，内核只能猜
                        if (fx.instance() == null || !fx.instance().startsWith("$.")) {
                            issues.add("事件 " + ev.key() + " 的属性作用缺少实例定位 instance");
                        }
                    }
                    case "metric.observe" -> {
                        if (!metricKeys.contains(fx.metric())) {
                            issues.add("事件 " + ev.key() + " 引用了未声明指标：" + fx.metric());
                        }
                        if (fx.entity() == null || !entityKeys.contains(fx.entity())) {
                            issues.add("事件 " + ev.key() + " 的指标作用实体不存在：" + fx.entity());
                        }
                        if (fx.instance() == null || !fx.instance().startsWith("$.")) {
                            issues.add("事件 " + ev.key() + " 的指标作用缺少实例定位 instance");
                        }
                    }
                    default -> issues.add("事件 " + ev.key() + " 的作用类型不合法：" + fx.kind());
                }
                for (String ref : effectPaths(fx)) {
                    if (!ref.startsWith("$.")) {
                        issues.add("事件 " + ev.key() + " 的作用字段不是 $. 路径：" + ref);
                        continue;
                    }
                    if (!ev.payloadFields().isEmpty() && !ev.payloadFields().contains(pathField(ref))) {
                        issues.add("事件 " + ev.key() + " 的字段引用未在 payload 中声明：" + ref);
                    }
                }
            }
        }

        for (MetricDef m : model.metrics()) {
            for (String input : m.inputs()) {
                if (!inputUniverse.contains(input)) {
                    issues.add("指标 " + m.key() + " 的输入不存在：" + input);
                }
            }
        }
        for (RuleDef r : model.rules()) {
            for (String input : r.inputs()) {
                if (!inputUniverse.contains(input)) {
                    issues.add("规则 " + r.key() + " 的输入不存在：" + input);
                }
            }
        }
        Set<String> viewKeys = new LinkedHashSet<>();
        for (ViewDef v : model.views()) {
            if (!viewKeys.add(v.key())) {
                issues.add("视图 key 重复：" + v.key());
            }
            if (!entityKeys.contains(v.entry())) {
                issues.add("视图 " + v.key() + " 的入口实体不存在：" + v.entry());
            }
            for (String field : v.fields()) {
                if (!inputUniverse.contains(field) && !relationKeys.contains(field)) {
                    issues.add("视图 " + v.key() + " 的字段既不是属性/指标也不是关系：" + field);
                }
            }
        }
        for (String pii : model.privacy().piiAttributes()) {
            if (!attrKeys.contains(pii)) {
                issues.add("privacy.piiAttributes 引用了未登记属性：" + pii);
            }
        }
    }

    /** 第 5 步：权重口径。有权重就必须和为 1；派生指标不得带权重。 */
    /**
     * 权重口径校验：<b>按评分组</b>各自求和，每组必须为 1。
     *
     * <p>早先这里是全场景一个总和。能力叠加引入后它立刻失效——
     * campus 的 0.4+0.35+0.25 与接单包的 0.3+0.25+0.45 语义上是两套评分，
     * 合起来 2.4 报错，说明校验口径本身错，不是配置错。
     * 分组之后每组仍要求自洽，监督力度没有放松。
     */
    private void checkMetricWeights(SceneModel model, List<String> issues) {
        Map<String, Double> sums = new LinkedHashMap<>();
        Map<String, Boolean> any = new LinkedHashMap<>();
        for (MetricDef m : model.metrics()) {
            if (m.derived()) {
                issues.add("指标 " + m.key() + " 是派生指标（kind=expression），不应写 weight");
            }
            if (m.weight() > 0) {
                String g = m.groupOr(model.sceneId());
                any.put(g, true);
                sums.merge(g, m.weight(), Double::sum);
            }
        }
        for (Map.Entry<String, Double> e : sums.entrySet()) {
            if (Boolean.TRUE.equals(any.get(e.getKey())) && Math.abs(e.getValue() - 1.0d) > 1e-6) {
                issues.add("评分组 " + e.getKey() + " 的指标权重之和应为 1，实际 " + e.getValue());
            }
        }
    }

    private List<String> effectPaths(EffectDef fx) {
        List<String> paths = new ArrayList<>();
        if (fx.from() != null) {
            paths.add(fx.from());
        }
        if (fx.to() != null) {
            paths.add(fx.to());
        }
        if (fx.value() != null && fx.value().startsWith("$.")) {
            paths.add(fx.value());
        }
        if (fx.validFrom() != null) {
            paths.add(fx.validFrom());
        }
        if (fx.validTo() != null) {
            paths.add(fx.validTo());
        }
        if (fx.observedAt() != null) {
            paths.add(fx.observedAt());
        }
        return paths;
    }

    private SceneSchemaValidator schemaValidator() {
        JsonNode local = schema;
        if (local == null) {
            synchronized (this) {
                local = schema;
                if (local == null) {
                    Path file = engineRoot.resolve("scene.schema.json");
                    try {
                        local = mapper.readTree(Files.readString(file));
                    } catch (IOException e) {
                        throw new SceneConfigException("读取场景 Schema 失败：" + e.getMessage());
                    }
                    schema = local;
                }
            }
        }
        return new SceneSchemaValidator(local);
    }

    private Path resolveSceneFile(String tenant, String sceneId) {
        if (!DEFAULT_TENANT.equals(tenant)) {
            Path tenantFile = tenantScenesDir(tenant).resolve(sceneId + ".json");
            if (Files.isRegularFile(tenantFile)) {
                return tenantFile;
            }
        }
        Path shared = engineRoot.resolve("scenes").resolve(sceneId + ".json");
        return Files.isRegularFile(shared) ? shared : null;
    }

    private Path tenantScenesDir(String tenant) {
        return engineRoot.resolve("tenants").resolve(tenant).resolve("scenes");
    }

    /**
     * 运行时配置的回落：租户目录优先，其次共享根目录。
     *
     * <p>default 租户不查租户目录：它的配置就是根目录那份，
     * 多查一次只会让"默认租户读的是哪份文件"多一种可能。
     */
    private Path resolveRuntimeFile(String tenant) {
        if (!DEFAULT_TENANT.equals(tenant)) {
            Path tenantFile = engineRoot.resolve("tenants").resolve(tenant).resolve("runtime.json");
            if (Files.isRegularFile(tenantFile)) {
                return tenantFile;
            }
        }
        Path shared = engineRoot.resolve("runtime.json");
        return Files.isRegularFile(shared) ? shared : null;
    }

    private List<String> listJsonIds(Path dir) {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .map(p -> p.getFileName().toString().replaceFirst("\\.json$", ""))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new SceneConfigException("读取场景目录失败：" + dir + "：" + e.getMessage());
        }
    }

    private static String normalizeTenant(String tenantId) {
        return tenantId == null || tenantId.isBlank() ? DEFAULT_TENANT : tenantId.trim();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static List<String> textList(JsonNode node, String field) {
        List<String> out = new ArrayList<>();
        JsonNode value = node.get(field);
        if (value != null && value.isArray()) {
            value.forEach(v -> out.add(v.asText()));
        }
        return List.copyOf(out);
    }

    private static String pathField(String path) {
        if (path == null || !path.startsWith("$.")) {
            return path;
        }
        String rest = path.substring(2);
        int dot = rest.indexOf('.');
        return dot < 0 ? rest : rest.substring(0, dot);
    }

    /**
     * 位置源类型归一。{@code mock} 是 P2/P3 用过的旧名，保留作别名并提示改用 {@code simulate}：
     * runtime.json 的 kind 已经通过接口暴露给前端，直接删旧名会让前端显示空值。
     */
    static String normalizePositionSourceKind(String kind) {
        if (kind == null || kind.isBlank()) {
            return "simulate";
        }
        String trimmed = kind.trim();
        if ("mock".equalsIgnoreCase(trimmed)) {
            log.warn("runtime.json 的 positionSource.kind=mock 已改名 simulate，本次按 simulate 处理");
            return "simulate";
        }
        return trimmed;
    }

    /**
     * 叠加重建后的属性声明：本包原始声明（含同名重复项）在前，被叠加包新增的在后。
     *
     * <p>为什么不能直接用 {@code attributes} 列表：那是按 key 去重后的运行期表，
     * 重建时用它会让「同名挂不同 owner」的冲突静默消失。
     */
    private static List<AttributeDef> mergeAttributeDeclarations(SceneModel parsed, List<AttributeDef> merged) {
        List<AttributeDef> out = new ArrayList<>(parsed.attributeDeclarations());
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (AttributeDef a : out) {
            seen.add(a.key());
        }
        for (AttributeDef a : merged) {
            if (!seen.contains(a.key())) {
                out.add(a);
            }
        }
        return out;
    }

    /** 文件字节的 SHA-256（小写十六进制）。用于切换幂等判定与配置对账。 */
    static String sha256(String content) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash);
        } catch (java.security.NoSuchAlgorithmException e) {
            // JDK 必然内置 SHA-256；走到这里是环境异常，不能静默返回 null 让指纹失真
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static List<String> limit(List<String> issues) {
        return issues.size() <= MAX_ISSUES ? List.copyOf(issues) : List.copyOf(issues.subList(0, MAX_ISSUES));
    }

    /** 运行时配置视图。密钥只保留环境变量名，读取值由调用方 resolve。 */
    public record RuntimeConfig(String tenantId, String defaultSceneId, String positionSourceKind,
                                String amapKeyEnv, PrivacyConfig privacy) {
        public static RuntimeConfig defaults() {
            return new RuntimeConfig(DEFAULT_TENANT, "campus", "simulate", "AMAP_KEY",
                    PrivacyConfig.disabled());
        }

        public String resolveAmapKey() {
            return System.getenv(amapKeyEnv);
        }

        /** 按当前配置造扰动器。关闭时返回 DISABLED，调用方不必再判开关。 */
        public PrivacyGuard guard() {
            if (privacy == null || !privacy.enabled()) {
                return PrivacyGuard.of(false,
                        privacy == null ? PrivacyConfig.DEFAULT_EPSILON : privacy.epsilon(),
                        privacy == null ? PrivacyConfig.DEFAULT_SENSITIVITY : privacy.sensitivity(),
                        privacy == null ? PrivacyConfig.DEFAULT_SEED : privacy.seed());
            }
            return PrivacyGuard.enabled(privacy.epsilon(), privacy.sensitivity(), privacy.seed());
        }
    }

    /**
     * 隐私扰动参数。
     *
     * <p>defaults 里 enabled=false、epsilon=1.0：默认不扰动，但保留一组能直接打开的参数，
     * 免得要用的人还得先猜一个 epsilon 该填多少。
     */
    public record PrivacyConfig(boolean enabled, double epsilon, double sensitivity,
                                String maskAction, long seed) {
        public static final double DEFAULT_EPSILON = 1.0d;
        public static final double DEFAULT_SENSITIVITY = 1.0d;
        public static final long DEFAULT_SEED = 20261126L;

        public static PrivacyConfig disabled() {
            return new PrivacyConfig(false, DEFAULT_EPSILON, DEFAULT_SENSITIVITY, SensitiveMasker.MASK, DEFAULT_SEED);
        }
    }
}
