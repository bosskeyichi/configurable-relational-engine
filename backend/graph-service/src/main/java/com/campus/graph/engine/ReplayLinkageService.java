package com.campus.graph.engine;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.domain.EventLogRow;
import com.campus.graph.position.PositionSource;
import com.campus.graph.position.PositionSourceSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 回放三联动（第九轮候选：{@code bindPositionSource} / {@code bindAlertStore} / {@code recomputeAfter}）。
 *
 * <h3>为什么三个都默认 false</h3>
 * 回放的既有语义是「重投事件」，加联动是扩大语义。默认开会让既有调用方的行为静默变化：
 * 调用方一行没改，写图之后却多了一次告警入队与一次重算，而接口返回看起来仍然正常。
 * 这类「升级后行为变了」最难查，所以三个开关必须显式打开。
 *
 * <h3>为什么位置源校验放在重放<b>之前</b></h3>
 * 设计文档 §3.2 明确「不健康直接拒绝，不做事后补」。事后补意味着已经写了一半图、
 * 再去补一份可能失败的数据，两份数据的先后关系无法解释。前置拒绝是唯一能让
 * 「这次重放到底影响了什么」保持确定的做法。
 */
@Service
public class ReplayLinkageService {

    private static final Logger log = LoggerFactory.getLogger(ReplayLinkageService.class);

    /** 入队来源标识。消费方据此区分「回放触发」与其它来源。 */
    public static final String SOURCE_REPLAY = "replay";

    /** 重算结果的三种状态：没做 / 做了 / 想做但做不了。 */
    public static final String RECOMPUTE_SKIPPED = "skipped";
    public static final String RECOMPUTE_DONE = "done";
    public static final String RECOMPUTE_UNAVAILABLE = "unavailable";

    private final AlertPendingQueue alertQueue;
    private final ReplayRecomputeTrigger recomputeTrigger;

    @Autowired
    public ReplayLinkageService(AlertPendingQueue alertQueue, ReplayRecomputeTrigger recomputeTrigger) {
        this.alertQueue = alertQueue;
        this.recomputeTrigger = recomputeTrigger;
    }

    /** 测试构造：不接重算触发时一律返回 unavailable。 */
    public ReplayLinkageService(AlertPendingQueue alertQueue) {
        this(alertQueue, ReplayRecomputeTrigger.unavailable());
    }

    /**
     * 重放前校验位置源。
     *
     * @throws BizException 40001 位置源不可用，调用方必须据此中止重放
     */
    public Map<String, Object> checkPositionSource() {
        PositionSourceSettings settings;
        try {
            settings = PositionSourceSettings.load(null);
        } catch (RuntimeException e) {
            // 装配失败也算不健康：配置错与源断流对"能不能重放"是同一个结论
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "位置源不可用，拒绝重放：" + e.getMessage());
        }
        PositionSource source;
        try {
            source = settings.createSource();
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "位置源装配失败，拒绝重放：" + e.getMessage());
        }
        // 接口方法名是 available()，设计文档写的 healthy() 在代码里不存在（开工前已核实）
        boolean ok = source.available();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", source.kind());
        out.put("available", ok);
        if (!ok) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "位置源 " + source.kind() + " 当前不可用，拒绝重放（bindPositionSource=true）");
        }
        return out;
    }

    /**
     * 重放后把本次涉及的主体写入告警 pending 队列。
     *
     * @param items 回放结果条目（含 decision/eventType/eventKey）
     * @return 入队统计
     */
    public Map<String, Object> bindAlertStore(List<Map<String, Object>> items) {
        List<AlertPendingQueue.Entry> enqueued = new ArrayList<>();
        int attempted = 0;
        int skippedNoSubject = 0;
        for (Map<String, Object> item : items) {
            Optional<Subject> subject = subjectOf(item);
            if (subject.isEmpty()) {
                skippedNoSubject++;
                continue;
            }
            attempted++;
            if (alertQueue.enqueue(subject.get().type(), subject.get().id(), SOURCE_REPLAY)) {
                enqueued.add(new AlertPendingQueue.Entry(subject.get().type(), subject.get().id(),
                        SOURCE_REPLAY, System.currentTimeMillis()));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enqueued", enqueued.size());
        out.put("attempted", attempted);
        out.put("duplicates", attempted - enqueued.size());
        out.put("skippedNoSubject", skippedNoSubject);
        List<Map<String, Object>> subjects = new ArrayList<>();
        for (AlertPendingQueue.Entry e : enqueued) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("subjectType", e.subjectType());
            m.put("subjectId", e.subjectId());
            subjects.add(m);
        }
        out.put("subjects", subjects);
        log.info("回放告警入队 enqueued={} attempted={} skippedNoSubject={}",
                enqueued.size(), attempted, skippedNoSubject);
        return out;
    }

    /**
     * 重放后同步触发一次该时间窗的轨迹重算。
     *
     * @return 重算结果；未接重算能力时如实返回 {@code unavailable}，不假装做过
     */
    public Map<String, Object> recomputeAfter(String sceneId, java.time.Instant from,
                                              java.time.Instant to) {
        long startedAt = System.currentTimeMillis();
        Map<String, Object> out = new LinkedHashMap<>();
        if (!recomputeTrigger.available()) {
            // 如实说"没做"：假装重算过会让运维以为告警已更新，实际还是旧结果
            out.put("status", RECOMPUTE_UNAVAILABLE);
            out.put("reason", "本服务未接入轨迹重算能力（realtime-service 的 /api/realtime/trajectory/rerun 未配置）");
            return out;
        }
        try {
            Map<String, Object> result = recomputeTrigger.recompute(sceneId, from, to);
            out.put("status", RECOMPUTE_DONE);
            out.putAll(result);
        } catch (RuntimeException e) {
            out.put("status", RECOMPUTE_UNAVAILABLE);
            out.put("reason", "重算调用失败：" + e.getMessage());
            log.warn("回放后重算失败 scene={} err={}", sceneId, e.getMessage());
        }
        out.put("elapsedMs", System.currentTimeMillis() - startedAt);
        return out;
    }

    /**
     * 从回放条目推导告警主体。
     *
     * <p>为什么不是从 event_log 读：那张表刻意不存事件体（幂等键是哈希，见 SceneEventKey 注释），
     * 主体 id 在里面根本没有。能用的只有事件类型与幂等键，而幂等键不可反解。
     * 因此主体只能来自<b>事件类型声明</b>——场景配置的 {@code eventTypes[].key} 本身就是
     * 业务动作名（{@code TASK_ACCEPTED}），按前缀归一到主体类型是当前唯一可靠的做法。
     *
     * <p>取不到主体时返回 empty 并计入 {@code skippedNoSubject}，不编一个占位 id：
     * 入队一条查不到东西的记录，比不入队更难排查。
     */
    static Optional<Subject> subjectOf(Map<String, Object> item) {
        Object eventTypeRaw = item.get("eventType");
        Object eventKeyRaw = item.get("eventKey");
        if (eventTypeRaw == null || eventKeyRaw == null) {
            return Optional.empty();
        }
        String eventType = String.valueOf(eventTypeRaw);
        // 幂等键是 SHA-256，只能作为"这条事件"的标识，不能当主体 id。
        // 主体类型从事件类型前缀取，主体 id 用幂等键：消费方拿它回查 event_log 定位具体事件。
        String subjectType = subjectTypeOf(eventType);
        if (subjectType == null) {
            return Optional.empty();
        }
        return Optional.of(new Subject(subjectType, String.valueOf(eventKeyRaw)));
    }

    /**
     * 事件类型 → 主体类型。未登记的返回 null（不猜）。
     *
     * <p>两套口径并存，因为两个场景的事件命名风格本来就不同：
     * <ul>
     *   <li><b>前缀式</b>（service-dispatch）：{@code TASK_ACCEPTED} / {@code COURIER_LOCATED}，
     *       事件名自带主体类型；</li>
     *   <li><b>动词式</b>（campus）：{@code ENROLL} / {@code BORROW_BOOK} / {@code CANTEEN_CONSUME} /
     *       {@code JOIN_CLUB}，事件名是行为，主体要靠业务知识判断——这四类在校园场景里
     *       全部是学生行为。</li>
     * </ul>
     *
     * <p>动词式映射写成白名单而不是「默认 STUDENT」：默认值会让新增的、与学生对无关的事件
     * （比如将来加 {@code CLUB_DISSOLVED}）静默归到学生身上，而入队一条错主体比不入队更难查。
     */
    private static final java.util.Set<String> STUDENT_ACTIONS = java.util.Set.of(
            "ENROLL", "BORROW_BOOK", "CANTEEN_CONSUME", "JOIN_CLUB");

    static String subjectTypeOf(String eventType) {
        if (eventType == null || eventType.isBlank()) {
            return null;
        }
        String upper = eventType.toUpperCase(java.util.Locale.ROOT);
        if (upper.startsWith("TASK_")) {
            return "TASK";
        }
        if (upper.startsWith("COURIER_") || upper.startsWith("RIDER_")) {
            return "COURIER";
        }
        if (upper.startsWith("STUDENT_")) {
            return "STUDENT";
        }
        if (STUDENT_ACTIONS.contains(upper)) {
            return "STUDENT";
        }
        return null;
    }

    record Subject(String type, String id) {
    }
}
