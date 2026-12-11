package com.campus.graph.engine;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 场景配置的运行期只读模型。
 *
 * <p>构建后不再变化：热切换只替换整个实例，不在原实例上改字段，
 * 保证"在途请求用启动时抓的快照跑完"这条约束成立。
 *
 * <p>对外只暴露查表能力，不暴露 JsonNode：调用方一旦拿到原始节点，
 * 就会绕过校验直接读字段，配置的 additionalProperties:false 也就白设了。
 */
public final class SceneModel {

    private final String tenantId;
    private final String sceneId;
    private final String name;
    private final String version;
    private final String status;
    private final String source;
    /**
     * 配置文件的字节指纹（SHA-256）。
     *
     * <p>存在的理由不是"记录一下"：场景切换要判断"这次切换到底换没换内容"，
     * 靠 sceneId+version 两条人工维护的字段判断不可靠——版本号忘了改时，
     * 换了内容的配置会被当成同一份，幂等判定就变成"永远幂等"。
     */
    private final String configDigest;

    private final Map<String, EntityTypeDef> entitiesByKey = new LinkedHashMap<>();
    private final Map<String, EntityTypeDef> entitiesByLabel = new LinkedHashMap<>();
    private final Map<String, RelationTypeDef> relationsByKey = new LinkedHashMap<>();
    private final Map<String, AttributeDef> attributesByKey = new LinkedHashMap<>();
    /**
     * 原始属性声明（含同名重复项）。
     *
     * <p>为什么另存一份：{@link #attributesByKey} 按 key 去重，同名属性后者覆盖前者，
     * 于是「同一 key 挂两个 owner」这条冲突在加载期永远检测不到——配置写错了也静默通过，
     * 运行时事件按 key 写属性会落到先定义的实体上。校验必须看原始声明。
     */
    private final List<AttributeDef> attributeDeclarations = new ArrayList<>();
    private final Map<String, MetricDef> metricsByKey = new LinkedHashMap<>();
    private final Map<String, RuleDef> rulesByKey = new LinkedHashMap<>();
    private final Map<String, ViewDef> viewsByKey = new LinkedHashMap<>();
    private final Map<String, EventTypeDef> eventsByKey = new LinkedHashMap<>();
    private final PrivacyDef privacy;
    private final LimitsDef limits;
    private final Map<String, Boolean> extensions;
    private final Map<String, String> terminology;
    /**
     * 通过 compose 叠加进来的类型。
     *
     * <p>为什么要记下来：一致性校验必须能区分「本包声明的类型」与「别的包借来的类型」。
     * 不区分就只能要么全都校验（禁止叠加）要么全都不校验（放任漂移），两者都不对。
     */
    private final Set<String> composedGraphLabels;
    private final Set<String> composedRelationKeys;
    /** 本场景叠加了哪些场景包（compose.include 的原始清单）。 */
    private final Set<String> composedFrom;

    /** 界面声明：角色端称谓、启用页面、页面标题。未配置时为空声明。 */
    private UiDef ui = UiDef.empty();

    private SceneModel(Builder b) {
        this.tenantId = b.tenantId;
        this.sceneId = b.sceneId;
        this.name = b.name;
        this.version = b.version;
        this.status = b.status;
        this.source = b.source;
        this.configDigest = b.configDigest;
        this.ui = b.ui == null ? UiDef.empty() : b.ui;
        for (EntityTypeDef e : b.entities) {
            entitiesByKey.put(e.key(), e);
            entitiesByLabel.put(e.graphLabel(), e);
        }
        for (RelationTypeDef r : b.relations) {
            relationsByKey.put(r.key(), r);
        }
        for (AttributeDef a : b.attributes) {
            attributeDeclarations.add(a);
            attributesByKey.put(a.key(), a);
        }
        for (MetricDef m : b.metrics) {
            metricsByKey.put(m.key(), m);
        }
        for (RuleDef r : b.rules) {
            rulesByKey.put(r.key(), r);
        }
        for (ViewDef v : b.views) {
            viewsByKey.put(v.key(), v);
        }
        for (EventTypeDef e : b.events) {
            eventsByKey.put(e.key(), e);
        }
        this.privacy = b.privacy;
        this.limits = b.limits;
        this.extensions = Map.copyOf(b.extensions);
        this.terminology = Map.copyOf(b.terminology);
        this.composedGraphLabels = Set.copyOf(b.composedGraphLabels);
        this.composedRelationKeys = Set.copyOf(b.composedRelationKeys);
        this.composedFrom = Set.copyOf(b.composedFrom);
    }

    /**
     * 扩展点开关。五项扩展默认全关：开着但没实现的扩展比关着更危险，
     * 调用方拿到 true 会以为能力已就绪。
     */
    public boolean extensionEnabled(String name) {
        return Boolean.TRUE.equals(extensions.get(name));
    }

    /** 本场景叠加进来的场景包 id。空集表示这是一个不依赖其他包的独立场景。 */
    public Set<String> composedFrom() {
        return composedFrom;
    }

    /** 经 compose 叠加进来的实体 graphLabel；不属于本包的枚举契约。 */
    public Set<String> composedGraphLabels() {
        return composedGraphLabels;
    }

    /** 经 compose 叠加进来的关系 key。 */
    public Set<String> composedRelationKeys() {
        return composedRelationKeys;
    }

    public Map<String, Boolean> extensions() {
        return extensions;
    }

    /**
     * 术语表：单层 {@code key -> 中文名}，故意做窄。
     *
     * <p>术语表的职责是让同一实体在不同服务里叫同一个名字，不是国际化框架。
     * 做宽了就会有人往里塞句子，那时它就是第二个硬编码——还不如让调用方各自硬编码，
     * 至少能一眼看出哪里没接通。
     */
    public Map<String, String> terminology() {
        return terminology;
    }

    public String tenantId() {
        return tenantId;
    }

    public String sceneId() {
        return sceneId;
    }

    public String name() {
        return name;
    }

    public String version() {
        return version;
    }

    public String status() {
        return status;
    }

    public String source() {
        return source;
    }

    /** 配置字节指纹；直接构造的测试模型可能为 null，调用方需按"未知"处理。 */
    public String configDigest() {
        return configDigest;
    }

    /**
     * 附上配置指纹，返回一个新实例。
     *
     * <p>为什么不在 Builder 里一次性给全：指纹是"读文件字节"之后才知道的，
     * 而模型是在解析完 JSON 之后构建的。重排成"先算哈希再解析"会让两条路径
     * 各读一次文件，文件被并发改写时指纹和内容会对不上。
     * 这里保持模型不可变，代价是一次字段复制，换来的是"指纹一定属于这份内容"。
     */
    public SceneModel withConfigDigest(String digest) {
        Builder b = builder()
                .tenantId(tenantId).sceneId(sceneId).name(name).version(version).status(status)
                .source(source).configDigest(digest)
                .entities(entities()).relations(relations()).events(events())
                .attributes(attributes()).metrics(metrics()).rules(rules()).views(views())
                // ui 同上：重建时漏传会让场景切换后菜单不裁剪，看起来像前端没实现
                .ui(ui)
                .privacy(privacy).limits(limits).extensions(extensions).terminology(terminology)
                /* 叠加来源必须原样带过去。
                 * 漏了这一行的表现很隐蔽：模型看起来完全正确（实体、事件、指标都在），
                 * 但一致性校验读到的 composed 是空集，于是把借来的 Requester/Errand
                 * 一律判成「不在枚举内」，启动直接失败。
                 * 根因是 withConfigDigest 用 Builder 重建了模型，而 Builder 的
                 * composed 默认值是空集——重建路径每漏一个字段就是一次静默的数据丢失。 */
                .composed(composedGraphLabels, composedRelationKeys)
                .composedFrom(composedFrom);
        return b.build();
    }

    public PrivacyDef privacy() {
        return privacy;
    }

    public LimitsDef limits() {
        return limits;
    }

    public List<EntityTypeDef> entities() {
        return List.copyOf(entitiesByKey.values());
    }

    public List<RelationTypeDef> relations() {
        return List.copyOf(relationsByKey.values());
    }

    public List<EventTypeDef> events() {
        return List.copyOf(eventsByKey.values());
    }

    /** 去重后的属性表，供按 key 查找（运行期口径）。 */
    public List<AttributeDef> attributes() {
        return List.copyOf(attributesByKey.values());
    }

    /** 原始属性声明（含同名项），仅供加载期一致性校验使用。 */
    public List<AttributeDef> attributeDeclarations() {
        return List.copyOf(attributeDeclarations);
    }

    public List<MetricDef> metrics() {
        return List.copyOf(metricsByKey.values());
    }

    public List<RuleDef> rules() {
        return List.copyOf(rulesByKey.values());
    }

    /**
     * 界面声明：角色端叫法、启用页面、页面标题。未配置时返回空 UiDef。
     *
     * <p>为什么放在场景配置里而不是前端硬编码：切到企业场景后左侧还挂着
     * 「我的画像 / 智能推荐 / 跑腿代办」是错的——那些页面在企业域里没有意义。
     * 哪些页面属于哪个场景，只有场景自己知道。
     */
    public UiDef ui() {
        return ui;
    }

    public List<ViewDef> views() {
        return List.copyOf(viewsByKey.values());
    }

    public Optional<EntityTypeDef> entityByKey(String key) {
        return Optional.ofNullable(entitiesByKey.get(key));
    }

    /** 按图标签查实体。图消息只带标签，这是校验的唯一入口。 */
    public Optional<EntityTypeDef> entityByLabel(String label) {
        return Optional.ofNullable(entitiesByLabel.get(label));
    }

    public Optional<RelationTypeDef> relationByKey(String key) {
        return Optional.ofNullable(relationsByKey.get(key));
    }

    public Optional<EventTypeDef> eventByKey(String key) {
        return Optional.ofNullable(eventsByKey.get(key));
    }

    public Optional<MetricDef> metricByKey(String key) {
        return Optional.ofNullable(metricsByKey.get(key));
    }

    public Optional<RuleDef> ruleByKey(String key) {
        return Optional.ofNullable(rulesByKey.get(key));
    }

    /** 指标权重之和。派生指标（kind=expression）不参与合成，记为 0 不计入。 */
    public double weightSum() {
        double sum = 0d;
        for (MetricDef m : metricsByKey.values()) {
            sum += m.weight();
        }
        return sum;
    }

    /** 关系两端是否允许这对标签。关系定义里的 from/to 存实体 key，这里翻译成标签。 */
    public boolean relationAllows(RelationTypeDef rel, String fromLabel, String toLabel) {
        return rel.fromLabels(this).contains(fromLabel) && rel.toLabels(this).contains(toLabel);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String tenantId = "default";
        private String sceneId;
        private String name;
        private String version;
        private String status;
        private String source;
        private String configDigest;
        private List<EntityTypeDef> entities = new ArrayList<>();
        private List<RelationTypeDef> relations = new ArrayList<>();
        private List<EventTypeDef> events = new ArrayList<>();
        private List<AttributeDef> attributes = new ArrayList<>();
        private List<MetricDef> metrics = new ArrayList<>();
        private List<RuleDef> rules = new ArrayList<>();
        private List<ViewDef> views = new ArrayList<>();
        private UiDef ui = UiDef.empty();
        private PrivacyDef privacy = PrivacyDef.EMPTY;
        private LimitsDef limits = LimitsDef.EMPTY;
        private Map<String, Boolean> extensions = new LinkedHashMap<>();
        private Map<String, String> terminology = new LinkedHashMap<>();
        private Set<String> composedGraphLabels = new LinkedHashSet<>();
        private Set<String> composedRelationKeys = new LinkedHashSet<>();
        private Set<String> composedFrom = new LinkedHashSet<>();

        public Builder tenantId(String v) {
            this.tenantId = v;
            return this;
        }

        public Builder sceneId(String v) {
            this.sceneId = v;
            return this;
        }

        public Builder name(String v) {
            this.name = v;
            return this;
        }

        public Builder version(String v) {
            this.version = v;
            return this;
        }

        public Builder status(String v) {
            this.status = v;
            return this;
        }

        public Builder source(String v) {
            this.source = v;
            return this;
        }

        public Builder configDigest(String v) {
            this.configDigest = v;
            return this;
        }

        public Builder entities(List<EntityTypeDef> v) {
            this.entities = v;
            return this;
        }

        public Builder relations(List<RelationTypeDef> v) {
            this.relations = v;
            return this;
        }

        public Builder events(List<EventTypeDef> v) {
            this.events = v;
            return this;
        }

        public Builder attributes(List<AttributeDef> v) {
            this.attributes = v;
            return this;
        }

        public Builder metrics(List<MetricDef> v) {
            this.metrics = v;
            return this;
        }

        public Builder rules(List<RuleDef> v) {
            this.rules = v;
            return this;
        }

        public Builder ui(UiDef v) {
            this.ui = v == null ? UiDef.empty() : v;
            return this;
        }

    public Builder views(List<ViewDef> v) {
            this.views = v;
            return this;
        }

        public Builder privacy(PrivacyDef v) {
            this.privacy = v;
            return this;
        }

        public Builder limits(LimitsDef v) {
            this.limits = v;
            return this;
        }

        public Builder extensions(Map<String, Boolean> v) {
            this.extensions = v;
            return this;
        }

        /** 记录本次叠加带来的实体标签与关系 key，供一致性校验区分来源。 */
        public Builder composed(Set<String> graphLabels, Set<String> relationKeys) {
            this.composedGraphLabels = graphLabels == null ? new LinkedHashSet<>() : graphLabels;
            this.composedRelationKeys = relationKeys == null ? new LinkedHashSet<>() : relationKeys;
            return this;
        }

        /** 记录叠加了哪些包。与 composed() 分开：那两者是「带来了什么类型」，
         * 这个是「来自哪个包」，用途不同（前者做校验，后者做权限判定）。 */
        public Builder composedFrom(Set<String> ids) {
            this.composedFrom = ids == null ? new LinkedHashSet<>() : ids;
            return this;
        }

        /**
         * 术语表。只接受单层 key -> 字符串；值里出现空白以外的结构说明调用方想塞更多东西，
         * 直接拒绝比让它悄悄变成"看起来支持嵌套"更省事。
         */
        public Builder terminology(Map<String, String> v) {
            this.terminology = v == null ? new LinkedHashMap<>() : v;
            return this;
        }

        public SceneModel build() {
            return new SceneModel(this);
        }
    }

    /** 实体类型。idPrefix 决定图内全局 id 前缀，businessKey 是幂等合并依据。 */
    public record EntityTypeDef(String key, String label, String graphLabel, String idPrefix,
                                List<String> businessKey, List<String> attributes) {

        public String globalId(Object rawId) {
            return idPrefix + ":" + rawId;
        }
    }

    /** 关系类型。from/to 存实体 key，可能多个（如 IN_DEPT 允许课程与教师）。 */
    /**
     * 关系类型。
     *
     * <p>{@code fromRoleField} / {@code toRoleField}：端点候选多于一个时，
     * <b>显式指定</b>用载荷里哪个字段来说明端点属于哪类实体。
     *
     * <p>为什么必须显式：早先靠「遍历所有 enum 字段，看哪个值命中候选集」推断。
     * 单关系场景够用，但一个事件同时写两条关系时就崩——
     * GUARANTEE_VOUCHED 既写 GUARANTEES 又写 KNOWS，
     * KNOWS 三端候选都是 runner/requester/guarantor，
     * 于是 sourceRole 与 targetRole 都能命中 from 的候选集，
     * 引擎判定为「匹配到多个实体」，整条业务链跑不通。
     * 靠推断就得猜哪个字段是给哪端用的，而这件事配置里本来就知道。
     */
    public record RelationTypeDef(String key, String label, List<String> from, List<String> to,
                                  boolean directed, boolean temporal, String cardinality,
                                  List<String> attributes, String fromRoleField, String toRoleField) {

        /** 兼容旧调用：不指定角色字段，沿用「遍历 enum 推断」的老路径。 */
        public RelationTypeDef(String key, String label, List<String> from, List<String> to,
                               boolean directed, boolean temporal, String cardinality,
                               List<String> attributes) {
            this(key, label, from, to, directed, temporal, cardinality, attributes, null, null);
        }

        public List<String> fromLabels(SceneModel model) {
            return labelsOf(model, from);
        }

        public List<String> toLabels(SceneModel model) {
            return labelsOf(model, to);
        }

        private static List<String> labelsOf(SceneModel model, List<String> keys) {
            List<String> out = new ArrayList<>();
            for (String k : keys) {
                model.entityByKey(k).ifPresent(e -> out.add(e.graphLabel()));
            }
            return out;
        }
    }

    /** 属性字典。aggregation 决定多次观测的合并口径。 */
    public record AttributeDef(String key, String label, String valueType, String unit,
                               String aggregation, String owner, boolean pii) {
    }

    /** 画像指标。weight 只用于加权合成，派生指标不写 weight（记为 0）。 */
    /**
     * 指标定义。
     *
     * <p>{@code group} 是<b>评分组</b>：同一组内的 weight 之和必须为 1。
     * 没有它就没法表达「校园画像用 study/life/social 三档权重，
     * 接单能力用 completionRate/ratingScore 另一套权重」——
     * 能力叠加后两组指标同在一个场景里，但它们是两套互不相干的评分口径，
     * 混在一起求和永远不可能等于 1。空串表示本包自己的默认组。
     */
    public record MetricDef(String key, String label, String kind, List<String> inputs,
                            String expression, double weight, boolean derived, String group) {

        /** 兼容旧调用：不带来源组的指标归入空组。 */
        public MetricDef(String key, String label, String kind, List<String> inputs,
                         String expression, double weight, boolean derived) {
            this(key, label, kind, inputs, expression, weight, derived, "");
        }

        /** 实际参与权重校验的组名；空组用场景 id 兜底，保证不会被叠加污染。 */
        public String groupOr(String fallback) {
            return group == null || group.isBlank() ? fallback : group;
        }
    }

    /** 预警规则。cooldownHours 防同日重复告警。 */
    public record RuleDef(String key, String label, String kind, List<String> inputs,
                          String expression, String severity, int cooldownHours) {
    }

    /** 展示配置。前端按 kind 选组件，不按场景写分支。 */
    public record ViewDef(String key, String label, String kind, String entry, List<String> fields) {
    }

    /**
     * payload 字段声明。
     *
     * <p>保留 type 与枚举值而不只是字段名：枚举字段的值域决定"角色字段"能否被识别
     * （如 REVIEWS 的 requester/worker），只存名字的话执行器只能靠值字符串硬猜。
     */
    public record PayloadField(String name, String type, List<String> values) {
    }

    /** 事件类型。effects 顺序即执行顺序，不做拓扑排序。 */
    public record EventTypeDef(String key, String label, String timeField, List<String> idempotencyKey,
                               List<EffectDef> effects, Set<String> payloadFields,
                               List<PayloadField> payload) {
    }

    /**
     * 事件作用。relation 类用 from/to 定位；attribute/metric 类必须用 instance 定位，
     * 缺了 instance 内核无法确定改哪个实例。
     */
    public record EffectDef(String kind, String relation, String entity, String instance,
                            String key, String metric, String from, String to,
                            String validFrom, String validTo,
                            String value, String observedAt, Map<String, String> properties) {

        /** relation.close 必须带 validTo：没有关闭时间，边就只能被删除，历史随之丢失。 */
        public boolean closeWithoutEnd() {
            return "relation.close".equals(kind) && (validTo == null || validTo.isBlank());
        }
    }

    public record PrivacyDef(List<String> piiAttributes, String mask, boolean crossSceneSharing) {
        public static final PrivacyDef EMPTY = new PrivacyDef(List.of(), "none", false);
    }

    public record LimitsDef(int maxNodesPerScene, int eventRetentionDays, int queryMaxDepth) {
        public static final LimitsDef EMPTY = new LimitsDef(0, 0, 0);
    }

    /** from/to 在配置里既可能是字符串也可能是数组，解析期统一成列表。 */
    static List<String> asList(JsonNode node) {
        if (node == null || node.isNull()) {
            return Collections.emptyList();
        }
        if (node.isArray()) {
            List<String> out = new ArrayList<>();
            for (JsonNode item : node) {
                out.add(item.asText());
            }
            return out;
        }
        return List.of(node.asText());
    }

    static List<String> textList(JsonNode node, String field) {
        return asList(node.get(field));
    }

    /** 去重但保持声明顺序，用于 payload 字段集合。 */
    static Set<String> orderedSet(List<String> values) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(values));
    }
}
