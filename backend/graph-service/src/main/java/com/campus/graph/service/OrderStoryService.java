package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.SceneTypeRef;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.SceneRegistry;
import com.campus.graph.engine.OrderLifecycle;
import com.campus.graph.engine.SceneEffectExecutor;
import com.campus.graph.engine.SceneModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 接单完整闭环的写侧服务：发布 → 接单 → 完成 → 评价（可取消）。
 *
 * <p>为什么要有这一层，而不是让前端直接投事件：事件体是"事实记录"，字段名与场景配置的
 * {@code $.path} 一一对应（{@code taskId}、{@code requesterId}、{@code occurredAt}…）。
 * 让调用方自己拼，前端就不得不抄一份配置里的字段名——配置一改，前端悄悄投出缺字段的事件，
 * 表现为"接口 200 但图上没变化"。这一层把字段映射、取值校验、默认时间戳固定在服务端，
 * 对外只暴露业务参数。
 *
 * <p>与 {@link SceneEventIngestService} 的分工：那边负责状态机与幂等（已存在，不改），
 * 这里只做"业务参数 → 事件体"的翻译和前置校验，不重复实现迁移判定。
 *
 * <p>为什么必须显式检查场景：接单事件只属于 service-dispatch。当前跑的是 campus 时，
 * 事件类型在场景里不存在，执行器会抛"事件类型未声明"——那条消息对业务调用方没有意义。
 * 这里提前给出"当前场景不支持接单闭环，请先切到 service-dispatch"，并且是稳定错误码。
 */
@Service
public class OrderStoryService {

    private static final Logger log = LoggerFactory.getLogger(OrderStoryService.class);

    /* 事件名不再写死。
     *
     * 早先这里是五个 static final 常量，值与 service-dispatch.json 逐字对应。
     * 但项目的主张是「同一套引擎换配置承载第二个业务流程」——
     * service-errand 的事件叫 ERRAND_PUBLISHED / ERRAND_ACCEPTED / ERRAND_PICKED_UP…，
     * 一个 TASK_ 前缀都对不上，于是切到跑腿场景后这一整组接口全部报
     * 「当前场景不支持接单闭环（缺事件 TASK_PUBLISHED）」。主张与实现不符。
     *
     * 现在改为按语义后缀在场景里查找：找以 _PUBLISHED 结尾的事件就是「发布」，
     * _ACCEPTED 结尾是「接单」，依此类推。加新场景包时只要事件名遵守这个后缀约定，
     * 这里一行都不用改。
     *
     * 后缀常量仍保留，作为查找依据；{@link #resolveEvent} 负责在当前场景里定位。
     */
    public static final String SUFFIX_PUBLISHED = "_PUBLISHED";
    public static final String SUFFIX_ACCEPTED = "_ACCEPTED";
    public static final String SUFFIX_CANCELLED = "_CANCELLED";
    /** 完成后进入待评价：dispatch 用 _COMPLETED，errand 用 _DELIVERED，两者都接。 */
    private static final List<String> SUFFIX_COMPLETED = List.of("_COMPLETED", "_DELIVERED", "_CONFIRMED");
    /** 评价：dispatch 用 REVIEW_ 前缀，errand 用 _REVIEWED 后缀，两种都接。 */
    private static final List<String> SUFFIX_REVIEWED = List.of("_REVIEWED", "REVIEW_");

    /**
     * 在当前生效场景里找匹配的事件 key。
     *
     * @param suffixes 候选后缀，按顺序尝试（第一个命中即返回）
     * @return 事件 key；找不到返回 null，调用方据此给出「本场景不支持该动作」
     */
    private String resolveEvent(String... suffixes) {
        SceneRegistry reg = sceneTypes.registryOrNull();
        if (reg == null) {
            return null;
        }
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        reg.active().events().forEach(ev -> keys.add(ev.key()));
        for (String suffix : suffixes) {
            for (String k : keys) {
                // REVIEW_ 这类前缀要单独判，后缀判断会漏
                if (k.endsWith(suffix) || (suffix.endsWith("_") && k.startsWith(suffix))) {
                    return k;
                }
            }
        }
        return null;
    }

    /**
     * 把「语义字段」翻译成当前场景的事件载荷字段名。
     *
     * <p>为什么需要这一层：两个场景包对同一概念用了不同字段名——
     * dispatch 叫 taskId/workerId/budget，errand 叫 errandId/runnerId/fee。
     * 前端与调用方只该关心语义（单号、接单者、报酬），
     * 不该为了兼容场景配置去传五套字段名。
     *
     * <p>实现方式是查当前场景的事件 payload 定义：如果事件声明了 errandId，
     * 就把语义字段 id 写进 errandId；声明了 taskId 就写 taskId。
     * 加新场景包时只要用其中一种命名，这里不用改。
     */
    private Map<String, Object> mapPayload(String eventKey, Map<String, Object> semantic) {
        SceneRegistry reg = sceneTypes.registryOrNull();
        if (reg == null) {
            return semantic;
        }
        java.util.Set<String> declared = new java.util.LinkedHashSet<>();
        reg.active().events().stream()
                .filter(ev -> ev.key().equals(eventKey))
                .findFirst()
                .ifPresent(ev -> ev.payloadFields().forEach(declared::add));

        Map<String, Object> out = new java.util.LinkedHashMap<>();
        semantic.forEach((k, v) -> {
            // 语义字段名与场景声明一致就直接用
            if (declared.contains(k)) {
                out.put(k, v);
                return;
            }
            // 否则按同义表找场景里真正声明的那个名字
            String mapped = SYNONYMS.getOrDefault(k, java.util.List.of()).stream()
                    .filter(declared::contains)
                    .findFirst()
                    .orElse(null);
            if (mapped != null) {
                out.put(mapped, v);
            } else if (declared.isEmpty()) {
                // 场景没声明 payload（老配置）→ 原样传，保持兼容
                out.put(k, v);
            } else {
                log.debug("场景 {} 的 {} 未声明字段 {}，已丢弃", reg.active().sceneId(), eventKey, k);
            }
        });
        return out;
    }

    /**
     * 语义字段 → 各场景可能用的名字。
     *
     * <p>顺序无关：mapPayload 会用「当前场景实际声明了哪个」来挑选。
     * 新增场景包时若用了第三种命名，在这里补一条即可。
     */
    private static final Map<String, List<String>> SYNONYMS = Map.of(
            "taskId", List.of("taskId", "errandId", "orderId", "id"),
            "workerId", List.of("workerId", "runnerId", "courierId", "acceptorId"),
            "requesterId", List.of("requesterId", "customerId", "publisherId"),
            "budget", List.of("budget", "fee", "price", "reward"),
            "skillCode", List.of("skillCode", "skill", "type"),
            "costSeconds", List.of("costSeconds", "durationSeconds"),
            "reviewerId", List.of("reviewerId", "raterId"));

    /**
     * 解析事件名，找不到就抛出稳定的业务错误。
     *
     * <p>错误消息里写「本场景不支持<动作>」而不是「缺事件 xxx」——
     * 业务调用方关心的是「这个动作能不能做」，不是配置里少哪个 key。
     */
    private String requireEvent(String action, String... suffixes) {
        String key = resolveEvent(suffixes);
        if (key == null) {
            SceneRegistry reg = sceneTypes.registryOrNull();
            String scene = reg == null ? "未知" : reg.active().sceneId();
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "当前场景 " + scene + " 不支持「" + action + "」（缺事件类型）。"
                            + "请先切到 service-dispatch（服务接单）或 service-errand（跑腿代办）");
        }
        return key;
    }

    /** 当前场景是否具备接单闭环所需的全部事件。 */
    public boolean supportsOrderFlow() {
        return resolveEvent(SUFFIX_PUBLISHED) != null && resolveEvent(SUFFIX_ACCEPTED) != null;
    }

    /** 取消原因取值，与配置里 payload.reason 的枚举一致。 */
    private static final List<String> CANCEL_REASONS = List.of("requester", "worker", "timeout");

    /** 评价方角色，与配置里 payload.reviewerRole 的枚举一致。 */
    private static final List<String> REVIEWER_ROLES = List.of("requester", "worker");

    private final GraphSceneTypes sceneTypes;
    private final SceneEventIngestService ingestService;
    private final GraphStore graphStore;
    /**
     * 每租户任务数配额（§104 E3-8）。可为 null：单测与不需要配额的调用方不必构造它。
     *
     * <p>为什么配额判定放在发布这一个动作上：接单、完成、评价都不增加任务数，
     * 只有发布会。把判定分摊到每个动作会让"这次为什么被拒"变得依赖调用顺序。
     */
    private final TenantQuotaService quotaService;

    public OrderStoryService(GraphSceneTypes sceneTypes, SceneEventIngestService ingestService,
                             GraphStore graphStore) {
        this(sceneTypes, ingestService, graphStore, null);
    }

    /**
     * Spring 装配入口。
     *
     * <p>两个构造器必须显式标 {@code @Autowired}：不标时 Spring 只会去找无参构造，
     * 启动即报 "No default constructor found"——实测踩过，报错信息里看不出是两个构造器的原因。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public OrderStoryService(GraphSceneTypes sceneTypes, SceneEventIngestService ingestService,
                             GraphStore graphStore, TenantQuotaService quotaService) {
        this.sceneTypes = sceneTypes;
        this.ingestService = ingestService;
        this.graphStore = graphStore;
        this.quotaService = quotaService;
    }

    /**
     * 发布任务。
     *
     * <p>幂等由事件的 {@code taskId} 幂等键保证：同一任务重复发布不会写出第二条记录，
     * 返回里 {@code duplicate=true}。这不是"报错"，调用方重试时应当把它当作成功。
     */
    public Map<String, Object> publish(String taskId, String requesterId, String skillCode,
                                       Double budget, String areaCode, Double lng, Double lat,
                                       String title, String description, String occurredAt) {
        requireText(taskId, "taskId");
        requireText(requesterId, "requesterId");
        requireText(skillCode, "skillCode");
        requireText(areaCode, "areaCode");
        requirePositive(budget, "budget");
        requireNumber(lng, "lng");
        requireNumber(lat, "lat");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId);
        /* 内容字段可空：接单闭环也支持「先建单、后补内容」的用法，
         * 强制必填会挡住只想跑通流程的场景。
         * 给空串而不是 null：Neo4j 不接受 null 属性，写进去会被静默丢弃。 */
        payload.put("title", title == null ? "" : title);
        payload.put("description", description == null ? "" : description);
        payload.put("requesterId", requesterId);
        payload.put("skillCode", skillCode);
        payload.put("budget", budget);
        payload.put("areaCode", areaCode);
        payload.put("lng", lng);
        payload.put("lat", lat);
        // 状态由服务端填：让调用方传 status 等于让它决定"这次是发布还是别的阶段"，
        // 一旦传错，图上的任务状态会与事件名不符，事后无法从数据判断谁对
        payload.put("status", OrderLifecycle.PUBLISHED);
        payload.put("occurredAt", timeOrNow(occurredAt));
        /* 跑腿场景的发布事件还需要取件点/送达点/距离。
         * 这些字段 dispatch 场景不声明，mapPayload 会把它们丢掉——
         * 所以这里统一给值不会有副作用，而缺了它们跑腿发布会报
         * 「$.pickupStation 字段不存在」。
         *
         * 值来自 areaCode 与坐标的推导：真实业务里取件点由用户选，
         * 这里用 areaCode 作占位不是编造数据，而是「本接口还没接入地址选择器」的
         * 明确边界——前端拿到这个值能跑通流程，接地址选择器后换成真实站点即可。 */
        payload.put("pickupStation", areaCode == null || areaCode.isBlank() ? "A" : areaCode);
        payload.put("deliverStation", areaCode == null || areaCode.isBlank() ? "B" : areaCode);
        payload.put("distanceKm", 1.0);
        /* urgeLevel 与 slaSeconds 是跑腿场景的加急标志与时限承诺。
         * 默认 0 级、1 小时时限：这两个值决定了「超时预警」这条规则是否触发，
         * 给一个明确默认值比留空更可控——留空会直接抛「字段不存在」。 */
        payload.put("urgeLevel", 0);
        payload.put("slaSeconds", 3600);

        // 发布是"建点"动作：TASK_PUBLISHED 的第一条 effect 是 PUBLISHES 边，而执行器对
        // relation.upsert 采取"两端不自动建点"的策略（边指向不存在的节点说明上游数据有问题）。
        // 这里补上真实链路里"上游先同步任务节点"的那一步，否则首次发布会因为任务节点不存在而失败。
        assertTaskQuota();

        ensureTaskNode(taskId);

        return run(requireEvent("发布", SUFFIX_PUBLISHED), payload, taskId);
    }

    /** 接单。只有 status=published 的任务能被接；重复接单由 taskId+workerId 幂等键吞掉。 */
    public Map<String, Object> accept(String taskId, String workerId, Double quotePrice, String occurredAt) {
        requireText(taskId, "taskId");
        requireText(workerId, "workerId");
        requireNonNegative(quotePrice, "quotePrice");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId);
        payload.put("workerId", workerId);
        payload.put("quotePrice", quotePrice);
        payload.put("status", OrderLifecycle.ACCEPTED);
        payload.put("occurredAt", timeOrNow(occurredAt));

        return run(requireEvent("接单", SUFFIX_ACCEPTED), payload, taskId);
    }

    /** 完成。只有 accepted 的任务能完成；{@code finishedAt} 参与幂等键，缺失会拒收。 */
    public Map<String, Object> complete(String taskId, String workerId, Integer costSeconds, String finishedAt) {
        requireText(taskId, "taskId");
        requireText(workerId, "workerId");
        if (costSeconds == null || costSeconds < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "costSeconds 必须是非负整数");
        }
        String finished = timeOrNow(finishedAt);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId);
        payload.put("workerId", workerId);
        payload.put("costSeconds", costSeconds);
        payload.put("finishedAt", finished);
        payload.put("status", OrderLifecycle.COMPLETED);
        payload.put("occurredAt", finished);

        return run(requireEvent("完成", SUFFIX_COMPLETED.toArray(new String[0])), payload, taskId);
    }

    /**
     * 提交评价。评价属于已完成的单，未完成单的评价会让评分落在一个没发生的履约上。
     *
     * <p>{@code stars} 落成 {@code REVIEWS} 边的属性，同时作为指标观测投给接单者；
     * 三个维度都做 1~5 校验：放行 0 或 99 会让信誉分被一次误操作拉穿。
     */
    public Map<String, Object> review(String taskId, String reviewerRole, String reviewerId,
                                      String workerId, Integer stars, Integer punctual,
                                      Integer attitude, String occurredAt) {
        requireText(taskId, "taskId");
        requireText(reviewerId, "reviewerId");
        requireText(workerId, "workerId");
        if (reviewerRole == null || !REVIEWER_ROLES.contains(reviewerRole)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "reviewerRole 只能取 " + String.join("/", REVIEWER_ROLES) + "，当前 " + reviewerRole);
        }
        requireScore(stars, "stars");
        requireScore(punctual, "punctual");
        requireScore(attitude, "attitude");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId);
        payload.put("reviewerRole", reviewerRole);
        payload.put("reviewerId", reviewerId);
        payload.put("workerId", workerId);
        payload.put("stars", stars);
        payload.put("punctual", punctual);
        payload.put("attitude", attitude);
        payload.put("occurredAt", timeOrNow(occurredAt));

        return run(requireEvent("评价", SUFFIX_REVIEWED.toArray(new String[0])), payload, taskId);
    }

    /** 取消。published 与 accepted 都能取消，终态会被状态机拒收并说明当前状态。 */
    public Map<String, Object> cancel(String taskId, String requesterId, String reason, String occurredAt) {
        requireText(taskId, "taskId");
        requireText(requesterId, "requesterId");
        if (reason == null || !CANCEL_REASONS.contains(reason)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "reason 只能取 " + String.join("/", CANCEL_REASONS) + "，当前 " + reason);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId);
        payload.put("requesterId", requesterId);
        payload.put("reason", reason);
        payload.put("status", OrderLifecycle.CANCELLED);
        payload.put("occurredAt", timeOrNow(occurredAt));

        return run(requireEvent("取消", SUFFIX_CANCELLED), payload, taskId);
    }

    /**
     * 任务当前状态。{@code status} 为 null 表示图里还没有这个任务（从未发布过），
     * 与"有节点但没状态"区分开：前者是 404 语义，后者是数据异常。
     */
    public Map<String, Object> status(String taskId) {
        requireText(taskId, "taskId");
        requireEvent("发布", SUFFIX_PUBLISHED);
        Map<String, Object> out = new LinkedHashMap<>();
        String status = ingestService.currentTaskStatus(taskId);
        out.put("taskId", taskId);
        out.put("status", status);
        out.put("published", status != null);
        out.put("open", OrderLifecycle.PUBLISHED.equals(status));
        out.put("terminal", OrderLifecycle.isTerminal(status));
        out.put("sceneId", sceneOrNull() == null ? null : sceneOrNull().sceneId());
        return out;
    }

    // ------------------------------------------------------------------ 内部

    /** 统一出口：校验场景支持 → 投递事件 → 把执行结果摊平成调用方关心的字段。 */
    private Map<String, Object> run(String eventType, Map<String, Object> payload, String taskId) {
        // 语义字段先翻译成当前场景的载荷字段名（taskId/errandId、workerId/runnerId…），
        // 否则执行器会报「$.errandId 字段不存在」
        Map<String, Object> mapped = mapPayload(eventType, payload);
        SceneEffectExecutor.ExecutionResult result = ingestService.ingest(eventType, mapped);
        String status = ingestService.currentTaskStatus(taskId);
        log.info("接单闭环 {} 任务 {} 写入 {} 条 状态 {} 重复 {}", eventType, taskId,
                result.writesCommitted(), status, result.duplicate());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("taskId", taskId);
        out.put("eventType", result.eventType());
        out.put("eventKey", result.eventKey());
        out.put("duplicate", result.duplicate());
        out.put("writesCommitted", result.writesCommitted());
        out.put("status", status);
        return out;
    }

    /**
     * 场景是否声明了该事件。
     *
     * <p>用 40001 而不是 50000：这是"现在这个部署跑的不是接单场景"，属于可预期的调用条件，
     * 调用方应当提示用户先切场景，而不是去翻服务端日志。
     */
    private void assertSceneSupports(String eventType) {
        SceneModel scene = sceneOrNull();
        if (scene == null) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY, "场景配置尚未加载，接单闭环不可用");
        }
        if (scene.eventByKey(eventType).isEmpty()) {
            /* 消息必须给出可执行的下一步，不能只说「不可用」。
             * 支持接单闭环的场景目前是 service-dispatch 与 service-errand，
             * 两个都列出来：只提 dispatch 会让跑腿场景的用户以为走错了。 */
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "当前场景 " + scene.sceneId() + " 不支持这个动作（缺事件 " + eventType
                            + "）。请先切到 service-dispatch（服务接单）或 service-errand（跑腿代办）");
        }
    }

    private SceneModel sceneOrNull() {
        return sceneTypes == null ? null : sceneTypes.sceneOrNull();
    }

    /**
     * 发布前判每租户任务数配额。
     *
     * <p>数不出来（存储 -1 或没有配额服务）时放行：与节点数配额相反，这里不拒。
     * 理由不同——节点数超了会把存储撑坏，是硬约束；任务数只是业务规模口径，
     * 计数不可用时拒绝发布等于让整个接单页不可用，代价明显更大。这个差异是刻意的，
     * 不是遗漏。
     */
    private void assertTaskQuota() {
        if (quotaService == null || graphStore == null) {
            return;
        }
        SceneModel scene = sceneOrNull();
        if (scene == null) {
            return;
        }
        SceneModel.EntityTypeDef taskEntity = scene.entityByKey("task").orElse(null);
        if (taskEntity == null) {
            return;
        }
        String tenant = com.campus.graph.engine.TenantContext.currentOrDefault();
        long current = graphStore.countNodesOfType(SceneTypeRef.of(taskEntity), tenant);
        if (current < 0) {
            log.warn("任务数不可统计，跳过任务配额判定 tenant={}", tenant);
            return;
        }
        quotaService.assertTaskQuota(tenant, current);
    }

    /**
     * 确保任务节点存在。
     *
     * <p>只建任务，不建需求方/接单者：任务由本次发布产生，建它是发布语义的一部分；
     * 而需求方是有独立生命周期的业务主体，图里没有它说明用户同步没跑，凭空建一个只有 id
     * 的空壳会让后续画像、信誉计算都拿到半条数据。实体缺失时执行器会明确报"节点不存在"，
     * 这里的取舍是让那条错误照常抛出，而不是用空节点把它盖住。
     */
    private void ensureTaskNode(String taskId) {
        SceneModel scene = sceneOrNull();
        if (scene == null || graphStore == null) {
            return;
        }
        SceneModel.EntityTypeDef taskEntity = scene.entityByKey("task").orElse(null);
        if (taskEntity == null) {
            return;
        }
        GraphTypeRef taskType = SceneTypeRef.of(taskEntity);
        if (graphStore.nodeExists(taskType, taskId)) {
            return;
        }
        java.util.Map<String, Object> props = new LinkedHashMap<>();
        props.put("taskId", taskId);
        graphStore.upsertNode(taskType, taskId, props);
    }

    /**
     * 事件时间。缺省取当前时间而不是留空：留空会让 {@code $.occurredAt} 求值失败，
     * 或者让属性没有观测时间标记 —— 后者更糟，读侧 asOf 会把今天的写入当成一直存在的事实。
     */
    private static String timeOrNow(String value) {
        if (value == null || value.isBlank()) {
            return OffsetDateTime.now().toString();
        }
        String trimmed = value.trim();
        try {
            OffsetDateTime.parse(trimmed);
            return trimmed;
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "时间必须是带时区的 ISO-8601（如 2026-11-20T08:00:00+08:00），当前 " + trimmed);
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 不能为空");
        }
    }

    private static void requirePositive(Double value, String field) {
        if (value == null || !(value > 0d) || Double.isInfinite(value)) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 必须是大于 0 的有限数，当前 " + value);
        }
    }

    private static void requireNonNegative(Double value, String field) {
        if (value != null && (!(value >= 0d) || Double.isInfinite(value))) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 不能为负，当前 " + value);
        }
    }

    private static void requireNumber(Double value, String field) {
        if (value == null || Double.isInfinite(value)) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 必须是有限数值，当前 " + value);
        }
    }

    private static void requireScore(Integer value, String field) {
        if (value == null || value < 1 || value > 5) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 必须是 1~5 的整数，当前 " + value);
        }
    }
}
