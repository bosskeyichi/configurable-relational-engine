package com.campus.graph.engine;

import com.campus.graph.dao.EventLogDao;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.GraphAsOfFilter;
import com.campus.graph.domain.GraphEffectBatch;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.RelationTypeRef;
import com.campus.graph.domain.SceneRelationTypeRef;
import com.campus.graph.domain.SceneTypeRef;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 事件 effects 执行器：按场景配置把一条业务事件写进图。
 *
 * <p>执行顺序与幂等顺序按 docs/第二轮执行器设计.md §2.6/§2.7 落地：
 * 占位 PENDING → 求值构建整批写入 → 一次事务提交 → 回写 APPLIED/FAILED。
 * 一条事件一个事务，执行器自己不重试——上游 Kafka 是 at-least-once，重试会放大
 * attribute.delta 的重复。
 *
 * <p>三类写入的建点策略不同，这是有意为之：
 * <ul>
 *   <li>{@code relation.upsert} 两端<b>不自动建点</b>：边指向不存在的节点说明上游数据有问题，
 *       静默建点会在图里留下只有 id 没有属性的空壳，比写失败更难清理；</li>
 *   <li>{@code attribute.set} 的实例<b>自动建点</b>：属性写入本身就携带"这个实体存在"的信息；</li>
 *   <li>{@code attribute.delta} 与 {@code metric.observe} 的实例<b>不建点</b>：增量是对已有实体的观测，
 *       实体不存在时该报错而不是凭空创造。</li>
 * </ul>
 */
public class SceneEffectExecutor {

    private static final Logger log = LoggerFactory.getLogger(SceneEffectExecutor.class);
    /** Map 载荷转 JsonNode 用；共享一个实例，mapper 本身线程安全 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 时序边未声明 validFrom 时的告警标记，写进审计 detail */
    public static final String WARN_NO_VALID_FROM = "temporal 关系缺少 validFrom，退化为非时序写入";

    private final SceneModel scene;
    private final GraphStore graphStore;
    private final EventLogDao eventLog;
    private final FastPathCache fastPath;
    private final SceneMetricBuffer metrics;
    /**
     * 重复投递计数点。默认 noop，既有构造重载行为不变——
     * 这个计数只服务审计面板，不能因为没人注入就抛 NPE 或改变幂等语义。
     */
    private final DupCounter dupCounter;

    private final Map<String, GraphTypeRef> typesByEntityKey = new LinkedHashMap<>();
    private final Map<String, RelationTypeRef> relationsByKey = new LinkedHashMap<>();
    /** 当前事件声明的 payload 字段，用于多端点关系的角色判定 */
    private List<SceneModel.PayloadField> currentPayloadFields = List.of();

    public SceneEffectExecutor(SceneModel scene, GraphStore graphStore) {
        this(scene, graphStore, null, null, null, null);
    }

    public SceneEffectExecutor(SceneModel scene, GraphStore graphStore, EventLogDao eventLog) {
        this(scene, graphStore, eventLog, null, null, null);
    }

    public SceneEffectExecutor(SceneModel scene, GraphStore graphStore, EventLogDao eventLog,
                               FastPathCache fastPath, SceneMetricBuffer metrics) {
        this(scene, graphStore, eventLog, fastPath, metrics, null);
    }

    public SceneEffectExecutor(SceneModel scene, GraphStore graphStore, EventLogDao eventLog,
                               FastPathCache fastPath, SceneMetricBuffer metrics, DupCounter dupCounter) {
        this.dupCounter = dupCounter == null ? DupCounter.noop() : dupCounter;
        this.scene = scene;
        this.graphStore = graphStore;
        this.eventLog = eventLog;
        this.fastPath = fastPath == null ? FastPathCache.noop() : fastPath;
        this.metrics = metrics == null ? new SceneMetricBuffer() : metrics;
        for (SceneModel.EntityTypeDef def : scene.entities()) {
            typesByEntityKey.put(def.key(), SceneTypeRef.of(def));
        }
        for (SceneModel.RelationTypeDef def : scene.relations()) {
            relationsByKey.put(def.key(), SceneRelationTypeRef.of(scene, def));
        }
    }

    public SceneModel scene() {
        return scene;
    }

    public SceneMetricBuffer metrics() {
        return metrics;
    }

    /**
     * 重复投递计数接口。实现方只做内存累加并定时落桶；
     * 默认 noop 保证单测与未注入场景下行为完全不变。
     */
    public interface DupCounter {
        void record(String sceneId, String eventType);

        static DupCounter noop() {
            return (sceneId, eventType) -> {
            };
        }
    }

    /**
     * 用 Map 载荷执行一条事件。
     *
     * <p>位置源链路只产出 Map（{@code PositionEventDispatcher} 就是 {@code (key, Map) -> void}），
     * 在这里做一次转换，装配层写一行 lambda 即可接上，不必让位置包依赖 JsonNode。
     */
    public ExecutionResult execute(String eventTypeKey, Map<String, Object> payload) {
        JsonNode node = MAPPER.valueToTree(payload == null ? Map.of() : payload);
        return execute(SceneEvent.of(scene.sceneId(), eventTypeKey, null, node));
    }

    /**
     * 执行一条事件。
     *
     * @throws SceneEffectException effect 求值失败（字段缺失、类型不符）
     * @throws SceneConfigException 事件类型未声明、配置自相矛盾
     */
    public ExecutionResult execute(SceneEvent event) {
        SceneModel.EventTypeDef type = scene.eventByKey(event.eventType())
                .orElseThrow(() -> new SceneConfigException("事件类型未在场景 " + scene.sceneId()
                        + " 中声明：" + event.eventType()));

        String eventKey = SceneEventKey.compute(scene.sceneId(), type, event.payload());

        // 快路径：命中缓存直接返回。缓存不是正确性依据，只是省一次库读
        if (fastPath.seen(eventKey)) {
            dupCounter.record(scene.sceneId(), event.eventType());
            return ExecutionResult.duplicate(event.eventType(), eventKey);
        }
        // 正确性依据：唯一索引。占位失败的才是重复事件
        if (eventLog != null && !eventLog.tryClaim(eventKey, scene.sceneId(), event.eventType(),
                event.occurredAt(), event.traceId())) {
            fastPath.remember(eventKey);
            // 只在重复分支计数：正常写入不产生 dup，计数点落在热路径之外的那一支
            dupCounter.record(scene.sceneId(), event.eventType());
            return ExecutionResult.duplicate(event.eventType(), eventKey);
        }

        List<String> applied = new ArrayList<>();
        currentPayloadFields = type.payload();
        try {
            GraphEffectBatch batch = buildBatch(type, event, applied);
            int written = batch.isEmpty() ? 0 : graphStore.applyBatch(batch);
            commitMetrics();
            fastPath.remember(eventKey);
            if (eventLog != null) {
                eventLog.markApplied(eventKey);
            }
            return new ExecutionResult(event.eventType(), eventKey, false,
                    applied, written, metrics.drainCount());
        } catch (RuntimeException e) {
            metrics.clear();
            if (eventLog != null) {
                eventLog.markFailed(eventKey, e.getMessage());
            }
            throw e;
        } finally {
            currentPayloadFields = List.of();
        }
    }

    /** 按配置顺序构建整批写入。求值失败时抛出，此时一条都还没落图。 */
    private GraphEffectBatch buildBatch(SceneModel.EventTypeDef type, SceneEvent event, List<String> applied) {
        GraphEffectBatch batch = new GraphEffectBatch();
        JsonNode payload = event.payload() == null ? com.fasterxml.jackson.databind.node.JsonNodeFactory
                .instance.objectNode() : event.payload();
        List<SceneModel.EffectDef> effects = type.effects();
        for (int i = 0; i < effects.size(); i++) {
            SceneModel.EffectDef effect = effects.get(i);
            switch (effect.kind()) {
                case "relation.upsert" -> {
                    appendRelationUpsert(batch, effect, payload, type.key(), i);
                    applied.add("relation.upsert:" + effect.relation());
                }
                case "relation.close" -> {
                    appendRelationClose(batch, effect, payload, type.key(), i);
                    applied.add("relation.close:" + effect.relation());
                }
                case "attribute.set" -> {
                    appendAttributeSet(batch, effect, event, payload, type.key(), i);
                    applied.add("attribute.set:" + effect.key());
                }
                case "attribute.delta" -> {
                    appendAttributeDelta(batch, effect, event, payload, type.key(), i);
                    applied.add("attribute.delta:" + effect.key());
                }
                case "metric.observe" -> {
                    appendMetricObserve(effect, payload, type.key(), i);
                    applied.add("metric.observe:" + effect.metric());
                }
                default -> throw new SceneEffectException(type.key(), i, null,
                        "未知作用类型：" + effect.kind());
            }
        }
        return batch;
    }

    /**
     * 建边。
     *
     * <p>时序关系走版本化写入（validFrom 参与合并键），非时序关系走普通写入。
     * 时序关系没带 validFrom 时退化为普通写入并记告警——静默按普通边写会让
     * "进围栏再进围栏"只剩一段，而调用方以为拿到了历史。
     */
    private void appendRelationUpsert(GraphEffectBatch batch, SceneModel.EffectDef effect,
                                      JsonNode payload, String eventType, int index) {
        SceneModel.RelationTypeDef relDef = relationDef(effect.relation(), eventType, index);
        RelationTypeRef rel = relationsByKey.get(relDef.key());
        GraphTypeRef fromType = endpointType(relDef, true, payload, effect.from(), eventType, index);
        GraphTypeRef toType = endpointType(relDef, false, payload, effect.to(), eventType, index);
        String fromId = endpointId(EffectPathResolver.resolveText(effect.from(), payload, eventType, index));
        String toId = endpointId(EffectPathResolver.resolveText(effect.to(), payload, eventType, index));

        // 两端不自动建点：端点缺失说明上游数据有问题，交给 applyBatch 整批回滚
        requireNode(fromType, fromId, relDef.key(), eventType, index, "起点");
        requireNode(toType, toId, relDef.key(), eventType, index, "终点");

        Map<String, Object> props = new LinkedHashMap<>();
        effect.properties().forEach((name, path) ->
                props.put(name, unwrap(EffectPathResolver.resolve(path, payload, eventType, index))));

        String validFrom = effect.validFrom() == null ? null
                : EffectPathResolver.resolveText(effect.validFrom(), payload, eventType, index);
        if (relDef.temporal() && (validFrom == null || validFrom.isBlank())) {
            log.warn("{} 事件 {} 第 {} 条作用：{}", WARN_NO_VALID_FROM, eventType, index, relDef.key());
            validFrom = null;
        }
        // 终点类型必须一起传：多候选终点的关系上，存储层自己猜的类型可能与这里判的不同
        batch.addEdge(GraphEffectBatch.edge(fromType, fromId, rel, toType, toId, props, validFrom));
    }

    /** 关边：只写 validTo，不删边；找不到可关闭的边时跳过并由计入结果体现，不抛错。 */
    private void appendRelationClose(GraphEffectBatch batch, SceneModel.EffectDef effect,
                                     JsonNode payload, String eventType, int index) {
        SceneModel.RelationTypeDef relDef = relationDef(effect.relation(), eventType, index);
        if (effect.closeWithoutEnd()) {
            throw new SceneEffectException(eventType, index, null,
                    "relation.close 缺少 validTo：" + relDef.key());
        }
        RelationTypeRef rel = relationsByKey.get(relDef.key());
        GraphTypeRef fromType = endpointType(relDef, true, payload, effect.from(), eventType, index);
        GraphTypeRef toType = endpointType(relDef, false, payload, effect.to(), eventType, index);
        String fromId = endpointId(EffectPathResolver.resolveText(effect.from(), payload, eventType, index));
        String toId = endpointId(EffectPathResolver.resolveText(effect.to(), payload, eventType, index));
        String validTo = EffectPathResolver.resolveText(effect.validTo(), payload, eventType, index);

        Map<String, Object> props = new LinkedHashMap<>();
        effect.properties().forEach((name, path) ->
                props.put(name, unwrap(EffectPathResolver.resolve(path, payload, eventType, index))));
        batch.closeEdge(GraphEffectBatch.close(fromType, fromId, rel, toType, toId, validTo, props));
    }

    /** 属性覆盖：实例不存在就建点，属性携带"实体存在"的信息。 */
    private void appendAttributeSet(GraphEffectBatch batch, SceneModel.EffectDef effect, SceneEvent event,
                                    JsonNode payload, String eventType, int index) {
        GraphTypeRef type = entityType(effect.entity(), eventType, index);
        String instanceId = EffectPathResolver.resolveText(effect.instance(), payload, eventType, index);
        Object value = effectValue(effect.value(), payload, eventType, index);
        SceneModel.AttributeDef attr = attributeDef(effect.key(), eventType, index);

        if (!graphStore.nodeExists(type, instanceId)) {
            Map<String, Object> create = new LinkedHashMap<>();
            create.put(type.keyProperty(), instanceId);
            batch.addNode(GraphEffectBatch.node(type, instanceId, create));
        }
        batch.setProperty(GraphEffectBatch.set(type, instanceId, attr.key(),
                coerce(attr.valueType(), value)));
        markObservedAt(batch, type, instanceId, attr.key(), effect, event, eventType, index);
    }

    /**
     * 属性增量：按 aggregation 合并。
     *
     * <p>sum/count 用存储层原子增量（避免读改写竞态）；max/min 需要比大小，先读当前值再写；
     * avg 写 _sum 与 _n 两个辅助属性，由读侧算——图节点只存当前值，存不了观测序列，
     * 直接写"平均值"会让第二次观测把平均值当基准再算一次。
     */
    private void appendAttributeDelta(GraphEffectBatch batch, SceneModel.EffectDef effect, SceneEvent event,
                                      JsonNode payload, String eventType, int index) {
        GraphTypeRef type = entityType(effect.entity(), eventType, index);
        String instanceId = EffectPathResolver.resolveText(effect.instance(), payload, eventType, index);
        // 增量值允许写数字字面量（配置里常见的 value: 1），只有 $ 开头才当路径求值
        double delta = effect.value() != null && effect.value().startsWith("$")
                ? EffectPathResolver.resolveNumber(effect.value(), payload, eventType, index)
                : parseLiteral(effect.value(), eventType, index);
        SceneModel.AttributeDef attr = attributeDef(effect.key(), eventType, index);
        if (!graphStore.nodeExists(type, instanceId)) {
            throw new SceneEffectException(eventType, index, effect.instance(),
                    "增量写入的目标实体不存在：" + effect.entity() + ":" + instanceId);
        }
        switch (attr.aggregation() == null ? "last" : attr.aggregation()) {
            case "sum", "count" -> batch.incrementProperty(
                    GraphEffectBatch.increment(type, instanceId, attr.key(), delta));
            case "max", "min" -> {
                Map<String, Object> current = graphStore.nodeProps(type, instanceId);
                double base = current.get(attr.key()) instanceof Number n ? n.doubleValue() : Double.NaN;
                double merged = Double.isNaN(base) ? delta
                        : ("max".equals(attr.aggregation()) ? Math.max(base, delta) : Math.min(base, delta));
                batch.setProperty(GraphEffectBatch.set(type, instanceId, attr.key(),
                        coerce(attr.valueType(), merged)));
            }
            case "avg" -> {
                batch.incrementProperty(GraphEffectBatch.increment(type, instanceId, attr.key() + "_sum", delta));
                batch.incrementProperty(GraphEffectBatch.increment(type, instanceId, attr.key() + "_n", 1));
            }
            default -> batch.setProperty(GraphEffectBatch.set(type, instanceId, attr.key(),
                    coerce(attr.valueType(), delta)));
        }
        markObservedAt(batch, type, instanceId, attr.key(), effect, event, eventType, index);
    }

    /**
     * 给属性补写观测时间标记 {@code <key>ObservedAt}。
     *
     * <p>为什么必须写：读侧 asOf 裁剪靠这个后缀判断"属性是何时写进去的"。不写的话所有属性
     * 都被当成没有标记的存量数据，查历史时看到的是当前值——功能看起来能用，实际在撒谎。
     *
     * <p>观测时间取 effect 的 observedAt，缺省用事件时间；两者都没有时不写标记，
     * 该属性退回"始终可见"，与改造前的语义一致，不产生半个时间标记。
     *
     * <p>avg 聚合只写一份逻辑属性的标记（{@code <key>ObservedAt}），
     * 辅助属性 {@code _sum}/{@code _n} 不各自带标记：它们是一次聚合的两半，时间必然相同。
     */
    private void markObservedAt(GraphEffectBatch batch, GraphTypeRef type, String instanceId, String key,
                                SceneModel.EffectDef effect, SceneEvent event, String eventType, int index) {
        String text = effect.observedAt() == null ? null
                : EffectPathResolver.resolveText(effect.observedAt(), event.payload(), eventType, index);
        if (text == null || text.isBlank()) {
            text = event.occurredAt() == null ? null : event.occurredAt().toString();
        }
        if (text == null || text.isBlank()) {
            log.debug("{} 第 {} 条作用：属性 {} 既无 observedAt 也无事件时间，不写观测标记", eventType, index, key);
            return;
        }
        batch.setProperty(GraphEffectBatch.set(type, instanceId, key + GraphAsOfFilter.OBSERVED_AT_SUFFIX, text));
    }

    /** 指标观测：先进缓冲，事件提交时统一落属性。 */
    private void appendMetricObserve(SceneModel.EffectDef effect, JsonNode payload, String eventType, int index) {
        String instanceId = EffectPathResolver.resolveText(effect.instance(), payload, eventType, index);
        double value = EffectPathResolver.resolveNumber(effect.value(), payload, eventType, index);
        // 数值已经过 resolveNumber，不需要再解包；这里保持原样，避免双重转换
        String observedAt = effect.observedAt() == null ? null
                : EffectPathResolver.resolveText(effect.observedAt(), payload, eventType, index);
        metrics.observe(effect.metric(), effect.entity(), instanceId, value, observedAt);
    }

    /** 提交缓冲里的指标观测。默认实现只清空，接入画像计算时替换 sink。 */
    private void commitMetrics() {
        metrics.flush();
    }

    private void requireNode(GraphTypeRef type, String id, String relKey, String eventType,
                             int index, String side) {
        if (!graphStore.nodeExists(type, id)) {
            throw new SceneEffectException(eventType, index, null,
                    "关系 " + relKey + " 的" + side + "节点不存在：" + type.getLabel() + ":" + id);
        }
    }

    private SceneModel.RelationTypeDef relationDef(String key, String eventType, int index) {
        return scene.relationByKey(key).orElseThrow(() ->
                new SceneEffectException(eventType, index, null, "未声明关系：" + key));
    }

    private GraphTypeRef entityType(String entityKey, String eventType, int index) {
        GraphTypeRef type = typesByEntityKey.get(entityKey);
        if (type == null) {
            throw new SceneEffectException(eventType, index, null, "未声明实体：" + entityKey);
        }
        return type;
    }

    /**
     * 端点类型。
     *
     * <p>单实体关系直接取；多实体关系（如 REVIEWS 的 requester/worker）必须靠值里的
     * 全局 id 前缀区分，例如 {@code RQ:1} 表示 requester、{@code WK:1} 表示 worker。
     * 只给裸 id 时无法判断该挂到哪类实体，直接报错——猜错的代价是往图里写错类型的边，
     * 比拒收难清理得多。
     */
    private GraphTypeRef endpointType(SceneModel.RelationTypeDef rel, boolean fromSide,
                                      JsonNode payload, String path, String eventType, int index) {
        List<String> keys = fromSide ? rel.from() : rel.to();
        if (keys.size() == 1) {
            return entityType(keys.get(0), eventType, index);
        }
        String raw = EffectPathResolver.resolveText(path, payload, eventType, index);
        // 载荷里的 id 可能带租户前缀（t2|S:1），比对类型前缀前先剥掉，
        // 否则整段比对都会落空、把跨租户事件判成"前缀不在声明实体内"
        String tenantFree = com.campus.graph.domain.GraphIds.stripTenant(raw);
        int colon = tenantFree.indexOf(':');
        if (colon > 0) {
            String prefix = tenantFree.substring(0, colon);
            for (String key : keys) {
                GraphTypeRef candidate = typesByEntityKey.get(key);
                if (candidate != null
                        && com.campus.graph.domain.GraphIds.stripTenant(candidate.globalId(""))
                                .startsWith(prefix + ":")) {
                    return candidate;
                }
            }
            throw new SceneEffectException(eventType, index, path,
                    "关系 " + rel.key() + " 的端点前缀 " + prefix + " 不在声明实体 " + keys + " 内");
        }
        // 无前缀时按角色字段判定：事件的 payload 里若有一个字符串字段的值正好等于某个
        // 候选实体 key（如 reviewerRole=requester），就用它。要求唯一匹配，
        // 匹配不到或匹配多个都报错——这比按声明顺序取第一个安全，后者会把
        // worker 的评价静默挂到 requester 上。
        GraphTypeRef resolved = null;
        String matchedBy = null;
        /* 配置显式指定了角色字段时，只用那一个字段判定。
         *
         * 为什么不做「遍历所有 enum 字段」的推断：一个事件可以同时写多条关系，
         * 每条关系两端各有自己的角色字段。GUARANTEE_VOUCHED 写 GUARANTEES 与 KNOWS，
         * 而 KNOWS 三端候选都是 runner/requester/guarantor——
         * sourceRole 与 targetRole 都命中 from 的候选集，推断就会判成「匹配到多个实体」。
         * 配置里本来就清楚哪个字段属于哪一端，让引擎去猜只会猜错。 */
        String declaredRoleField = fromSide ? rel.fromRoleField() : rel.toRoleField();
        if (declaredRoleField != null && !declaredRoleField.isBlank()) {
            JsonNode v = payload.get(declaredRoleField);
            if (v != null && v.isTextual()) {
                for (String key : keys) {
                    if (key.equalsIgnoreCase(v.asText())) {
                        GraphTypeRef candidate = typesByEntityKey.get(key);
                        if (candidate != null) {
                            return candidate;
                        }
                    }
                }
                throw new SceneEffectException(eventType, index, path,
                        "关系 " + rel.key() + " 的角色字段 " + declaredRoleField + "=" + v.asText()
                                + " 不在声明实体 " + keys + " 内");
            }
            throw new SceneEffectException(eventType, index, path,
                    "关系 " + rel.key() + " 声明了端点角色字段 " + declaredRoleField
                            + "，但载荷里没有这个字段");
        }
        // 只看配置声明为 enum 的字段：其它字符串字段（任务号、区域码）可能恰好等于
        // 实体 key，拿它们判角色会误命中。
        for (SceneModel.PayloadField declared : currentPayloadFields) {
            if (!"enum".equals(declared.type()) || declared.values().isEmpty()) {
                continue;
            }
            JsonNode value = payload.get(declared.name());
            if (value == null || !value.isTextual()) {
                continue;
            }
            String text = value.asText();
            if (!declared.values().contains(text)) {
                continue;
            }
            for (String key : keys) {
                if (!key.equalsIgnoreCase(text)) {
                    continue;
                }
                GraphTypeRef candidate = typesByEntityKey.get(key);
                if (candidate == null) {
                    continue;
                }
                if (resolved != null && resolved != candidate) {
                    throw new SceneEffectException(eventType, index, path,
                            "关系 " + rel.key() + " 的端点角色字段匹配到多个实体（" + keys + "），无法确定类型");
                }
                resolved = candidate;
                matchedBy = declared.name();
            }
        }
        if (resolved == null) {
            throw new SceneEffectException(eventType, index, path,
                    "关系 " + rel.key() + " 的" + (fromSide ? "起点" : "终点") + "有多个实体（" + keys
                            + "），需要值带全局 id 前缀，或载荷里有一个字段的值等于实体 key");
        }
        log.debug("关系 {} 端点按角色字段 {} 判定为 {}", rel.key(), matchedBy, resolved.getLabel());
        return resolved;
    }

    /** 端点业务主键：去掉全局 id 前缀，存储层按主键存节点。 */
    private String endpointId(String raw) {
        int colon = raw.indexOf(':');
        return colon < 0 ? raw.trim() : raw.substring(colon + 1).trim();
    }

    private SceneModel.AttributeDef attributeDef(String key, String eventType, int index) {
        return scene.attributes().stream().filter(a -> a.key().equals(key)).findFirst()
                .orElseThrow(() -> new SceneEffectException(eventType, index, null,
                        "未声明属性：" + key));
    }

    /**
     * 作用值：{@code $} 开头取值，其余当字面量（配置允许写 1 这类计数常量）。
     *
     * <p>取值必须把 {@link JsonNode} 解包成 Java 原生值。直接返回 JsonNode 时，下游
     * {@code coerce} 的字符串分支会走 {@code String.valueOf(node)}，把 {@code "published"}
     * 写成带引号的字面量 {@code "published"}——图上看着有值，与外部传进来的状态字符串
     * 永远对不上，状态机也就永远判不通过。这类问题不会报错，只会静默错。
     */
    private Object effectValue(String raw, JsonNode payload, String eventType, int index) {
        if (raw == null) {
            throw new SceneEffectException(eventType, index, null, "作用值缺失");
        }
        if (raw.startsWith("$")) {
            return unwrap(EffectPathResolver.resolve(raw, payload, eventType, index));
        }
        return raw;
    }

    /** JsonNode 转 Java 原生值：文本/整数/浮点/布尔各归各位，否则按文本取。 */
    static Object unwrap(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isIntegralNumber()) {
            return node.asLong();
        }
        if (node.isNumber()) {
            return node.asDouble();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        return node.asText();
    }

    /** 数字字面量解析；配置里写了非数字就报错，不静默当 0。 */
    private double parseLiteral(String raw, String eventType, int index) {
        if (raw == null) {
            throw new SceneEffectException(eventType, index, null, "增量值缺失");
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            throw new SceneEffectException(eventType, index, null, "增量值不是数值：" + raw);
        }
    }

    private Object coerce(String valueType, Object value) {
        if (value == null || valueType == null) {
            return value;
        }
        double number = value instanceof Number n ? n.doubleValue() : Double.NaN;
        if (Double.isNaN(number) && value instanceof String s) {
            try {
                number = Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                number = Double.NaN;
            }
        }
        return switch (valueType) {
            case "integer" -> Double.isNaN(number) ? value : (long) Math.rint(number);
            case "number" -> Double.isNaN(number) ? value
                    : java.math.BigDecimal.valueOf(number).stripTrailingZeros().doubleValue();
            case "boolean" -> value instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(value));
            default -> value instanceof String s ? s : String.valueOf(value);
        };
    }

    public Set<String> entityKeys() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(typesByEntityKey.keySet()));
    }

    public Optional<RelationTypeRef> relationRef(String key) {
        return Optional.ofNullable(relationsByKey.get(key));
    }

    /** 执行结果。duplicate=true 表示幂等命中，未写图。 */
    public record ExecutionResult(String eventType, String eventKey, boolean duplicate,
                                  List<String> appliedEffects, int writesCommitted,
                                  int metricsObserved) {

        static ExecutionResult duplicate(String eventType, String eventKey) {
            return new ExecutionResult(eventType, eventKey, true, List.of(), 0, 0);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("eventType", eventType);
            out.put("eventKey", eventKey);
            out.put("duplicate", duplicate);
            out.put("appliedEffects", appliedEffects);
            out.put("writesCommitted", writesCommitted);
            out.put("metricsObserved", metricsObserved);
            return out;
        }
    }

    /**
     * 幂等快路径缓存。
     *
     * <p>只用来省一次库读：进程重启后失效是允许的，因为正确性在 event_log 唯一索引上。
     * 把它当正确性依据的写法（只查缓存不查库）会在多实例部署时重复写图。
     */
    public static final class FastPathCache {
        private final Map<String, Long> seen = Collections.synchronizedMap(
                new LinkedHashMap<>(1024, 0.75f, true) {
                    private static final long serialVersionUID = 1L;

                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                        return size() > 8192;
                    }
                });

        public static FastPathCache noop() {
            FastPathCache cache = new FastPathCache();
            cache.disabled = true;
            return cache;
        }

        private boolean disabled;

        public boolean seen(String eventKey) {
            return !disabled && seen.containsKey(eventKey);
        }

        public void remember(String eventKey) {
            if (!disabled) {
                seen.put(eventKey, System.currentTimeMillis());
            }
        }

        public void clear() {
            seen.clear();
        }

        public int size() {
            return seen.size();
        }
    }
}
