package com.campus.graph.engine;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.dao.AuditOperationDao;
import com.campus.graph.dao.EventLogDao;
import com.campus.graph.domain.EventLogRow;
import com.campus.graph.domain.GraphAsOfFilter;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.service.SceneEventIngestService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 事件回放（docs/第五轮事件回放与审计面板设计.md §1，契约 §4.13）。
 *
 * <p>先接受一个限制，否则整套实现会建在错的假设上：{@code event_log} 表里<b>没有事件体</b>。
 * {@link SceneEventKey} 算的是幂等字段的 SHA-256，注释写明"幂等字段可能含敏感值，落库等于
 * 把明文又抄一份"，所以 event_key 只保留判重能力、不可反解。靠一行 event_log 重放不出
 * 任何 effects 输入。
 *
 * <p>因此本接口的真实语义是<b>"重投演练 + 失败清单导出"</b>，不是"一键修复"：
 * <ul>
 *   <li>APPLIED 事件在 {@code tryClaim} 就返回 false，重放是空操作；</li>
 *   <li>FAILED 事件同样被挡住——{@code reclaimStale} 的 SQL 只匹配 PENDING；
 *       要修 FAILED 必须先走显式的 {@link #resetFailed}（K-01 确认），本类提供该动作；</li>
 *   <li>只有"卡死的 PENDING"能真正被重新占位执行，而那是进程崩溃后的正常恢复路径。</li>
 * </ul>
 *
 * <p>dry-run 与 apply 走<b>同一条判定函数</b> {@link #decide}，区别只在最后一步是否调
 * {@code ingest}。两套判定迟早会给出不同结果，"预演说 4 条、实际 3 条"这种偏差在排障时最耗信任。
 */
@Service
public class EventKeyReplayService {

    private static final Logger log = LoggerFactory.getLogger(EventKeyReplayService.class);

    /** 单次回放的窗口上限。超长窗口会全表扫 event_log，31 天是"常规排障在一周内"的保守取值。 */
    public static final int MAX_WINDOW_DAYS = 31;
    public static final int DEFAULT_LIMIT = 200;
    public static final int MAX_LIMIT = 1000;

    /** decision 固定四值，不在返回里出现自由文本判定。 */
    public static final String WOULD_REPLAY = "would-replay";
    public static final String REPLAYED = "replayed";
    public static final String SKIPPED = "skipped";
    public static final String FAILED = "failed";

    /**
     * reason 固定枚举，与契约 §4.13 逐字一致。
     *
     * <p>{@link #REASON_APPLIED} 覆盖两种"终态不可重放"：APPLIED（已提交）与 FAILED
     * （reclaimStale 只认 PENDING）。两者的修复路径不同，用 {@code needReset} 字段区分，
     * 不往 reason 里塞自由文本——枚举一旦有自由分支，前端就没法按值着色。
     */
    public static final String REASON_APPLIED = "已应用不可重放";
    public static final String REASON_NO_BODY = "上游无事件体";
    public static final String REASON_OUT_OF_WINDOW = "窗口外";
    public static final String REASON_SCENE_MISMATCH = "场景不一致";

    private static final String MODE_DRY_RUN = "dry-run";
    private static final String MODE_APPLY = "apply";

    private final EventLogDao eventLog;
    private final AuditOperationDao audit;
    private final SceneEventIngestService ingest;
    private final GraphSceneTypes sceneTypes;
    /** 上游事件体通道；默认空实现，见 {@link EventPayloadSource} */
    private final EventPayloadSource payloadSource;

    @Autowired
    public EventKeyReplayService(EventLogDao eventLog, AuditOperationDao audit,
                                 SceneEventIngestService ingest, GraphSceneTypes sceneTypes,
                                 EventPayloadSource payloadSource) {
        this.eventLog = eventLog;
        this.audit = audit;
        this.ingest = ingest;
        this.sceneTypes = sceneTypes;
        this.payloadSource = payloadSource == null ? EventPayloadSource.empty() : payloadSource;
    }

    /** 兼容旧装配：没有审计 DAO 与载荷通道时退化为"只判定"，仅供测试构造。 */
    public EventKeyReplayService(EventLogDao eventLog, SceneEventIngestService ingest,
                                 GraphSceneTypes sceneTypes) {
        this(eventLog, null, ingest, sceneTypes, EventPayloadSource.empty());
    }

    public EventKeyReplayService(EventLogDao eventLog, AuditOperationDao audit,
                                 SceneEventIngestService ingest, GraphSceneTypes sceneTypes) {
        this(eventLog, audit, ingest, sceneTypes, EventPayloadSource.empty());
    }

    /**
     * 一次回放请求。
     *
     * @param eventTypes 为空表示不限类型
     * @param statuses   为空时按契约默认 {@code ["FAILED"]}
     * @param mode       {@code dry-run} 只算不写；{@code apply} 真正执行
     * @throws BizException 40001 场景/窗口/类型/模式非法
     */
    public Map<String, Object> replay(String sceneId, String fromText, String toText,
                                      List<String> eventTypes, List<String> statuses,
                                      String mode, Integer limit, String operator) {
        String normalizedMode = normalizeMode(mode);
        Instant from = parseInstant(fromText, "from");
        Instant to = parseInstant(toText, "to");
        checkWindow(from, to);
        Set<String> typeFilter = validEventTypes(sceneId, eventTypes);
        List<String> statusFilter = normalizeStatuses(statuses);
        int cap = normalizeLimit(limit);

        List<EventLogRow> rows = new ArrayList<>();
        for (String status : statusFilter) {
            rows.addAll(eventLog.findWindow(sceneId, from, to, null, status, cap));
        }
        // 多 status 时按时间归并；同一行只在单 status 查询里出现一次，不会重复
        rows.sort(java.util.Comparator.comparing(
                (EventLogRow r) -> r.occurredAt() == null ? Instant.EPOCH : r.occurredAt())
                .thenComparing(EventLogRow::eventKey));
        if (rows.size() > cap) {
            rows = rows.subList(0, cap);
        }

        List<Map<String, Object>> items = new ArrayList<>();
        int wouldReplay = 0;
        int replayed = 0;
        int skipped = 0;
        int failed = 0;
        for (EventLogRow row : rows) {
            Map<String, Object> item = decide(row, from, to, sceneId, typeFilter);
            String decision = String.valueOf(item.get("decision"));
            if (WOULD_REPLAY.equals(decision) && MODE_APPLY.equals(normalizedMode)) {
                // apply：真正重投。走现有 ingest 入口，不新开写路径，也不写 event_log
                java.util.Optional<Map<String, Object>> payload =
                        payloadSource.findByEventKey(row.eventKey(), row.eventType());
                if (payload.isEmpty()) {
                    // 没有上游载荷就不执行：编一份假载荷去写图，比不写危险得多
                    item.put("decision", SKIPPED);
                    item.put("reason", REASON_NO_BODY);
                    skipped++;
                } else {
                    try {
                        ingest.ingest(row.eventType(), payload.get());
                        item.put("decision", REPLAYED);
                        replayed++;
                    } catch (RuntimeException e) {
                        item.put("decision", FAILED);
                        item.put("reason", truncate(e.getMessage()));
                        failed++;
                    }
                }
            } else if (WOULD_REPLAY.equals(decision)) {
                wouldReplay++;
            } else if (SKIPPED.equals(decision)) {
                skipped++;
            } else if (FAILED.equals(decision)) {
                failed++;
            }
            items.add(item);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", normalizedMode);
        out.put("sceneId", sceneId);
        Map<String, Object> window = new LinkedHashMap<>();
        window.put("from", GraphAsOfFilter.format(from));
        window.put("to", GraphAsOfFilter.format(to));
        out.put("window", window);
        out.put("scanned", rows.size());
        out.put("wouldReplay", wouldReplay);
        out.put("replayed", replayed);
        out.put("skipped", skipped);
        out.put("failed", failed);
        /* stateHash 验收：把「这次回放处理了哪些事件、各自什么决策」做成可复算指纹。
         * 只看 status 会把「APPLIED 但结果静默不一致」当成成功；前后两次同窗口同数据的
         * stateHash 必须一致，不一致就说明判定或数据漂移了。
         * 借鉴 event-driven-replay-kernel 的 bit-exact / hash-verified replay。 */
        out.put("stateHash", stateHash(sceneId, from, to, normalizedMode, items));
        out.put("stateHashAlgorithm", "SHA-256 over sceneId|window|mode|eventKey|decision|reason");
        out.put("items", items);

        if (audit != null) {
            String detail = "scanned=" + rows.size() + " replayed=" + replayed
                    + " wouldReplay=" + wouldReplay + " skipped=" + skipped + " failed=" + failed;
            audit.record("REPLAY", sceneId, from, to, normalizedMode, rows.size(),
                    MODE_APPLY.equals(normalizedMode) ? replayed : wouldReplay, operator, detail);
        }
        log.info("回放完成 mode={} scene={} scanned={} replayed={} wouldReplay={} skipped={} failed={}",
                normalizedMode, sceneId, rows.size(), replayed, wouldReplay, skipped, failed);
        return out;
    }

    /**
     * 单条事件的判定。dry-run 与 apply 共用这一个函数。
     *
     * <p>判定顺序按"信息量从高到低"：场景不一致 → 已应用 → 上游无体 → 窗口外。
     * 顺序会影响 reason 的可读性，不影响是否重放：任何一条命中都阻止重放。
     */
    Map<String, Object> decide(EventLogRow row, Instant from, Instant to,
                               String sceneId, Set<String> typeFilter) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("eventKey", row.eventKey());
        item.put("eventType", row.eventType());
        item.put("status", row.status());
        item.put("occurredAt", row.occurredAt() == null ? null : GraphAsOfFilter.format(row.occurredAt()));
        item.put("decision", WOULD_REPLAY);
        item.put("reason", null);

        if (sceneId != null && !sceneId.isBlank() && !sceneId.equals(row.sceneId())) {
            return skip(item, REASON_SCENE_MISMATCH);
        }
        if (!typeFilter.isEmpty() && !typeFilter.contains(row.eventType())) {
            return skip(item, REASON_SCENE_MISMATCH);
        }
        if (row.applied()) {
            // APPLIED 在 tryClaim 就返回 false，重放必然空转。如实标出来，别让运维以为重放过
            return skip(item, REASON_APPLIED);
        }
        if (row.occurredAt() != null) {
            if (from != null && row.occurredAt().isBefore(from)) {
                return skip(item, REASON_OUT_OF_WINDOW);
            }
            if (to != null && row.occurredAt().isAfter(to)) {
                return skip(item, REASON_OUT_OF_WINDOW);
            }
        }
        if (row.failed()) {
            // FAILED 无法通过重投修复：reclaimStale 只认 PENDING。这是设计事实，不是缺陷。
            // 要修必须先 resetFailed（K-01），因此不回 would-replay，避免运维以为重放能解决
            Map<String, Object> skipped = skip(item, REASON_APPLIED);
            skipped.put("needReset", true);
            return skipped;
        }
        if (row.pending()) {
            // 只有卡死的 PENDING 会被 reclaimStale 重新占位；未超时的会被 tryClaim 挡回
            boolean stuck = isStuck(row);
            item.put("decision", WOULD_REPLAY);
            item.put("reason", stuck ? null : REASON_APPLIED);
            if (!stuck) {
                item.put("decision", SKIPPED);
            }
        }
        return item;
    }

    /** 回放结果指纹：同一窗口、同一批事件、同一模式必须得到同一个值。 */
    static String stateHash(String sceneId, Instant from, Instant to, String mode,
                            List<Map<String, Object>> items) {
        StringBuilder sb = new StringBuilder();
        sb.append(sceneId == null ? "" : sceneId).append('|')
          .append(from == null ? "" : GraphAsOfFilter.format(from)).append('|')
          .append(to == null ? "" : GraphAsOfFilter.format(to)).append('|').append(mode);
        for (Map<String, Object> item : items) {
            sb.append('|').append(item.get("eventKey")).append(':')
              .append(item.get("decision")).append(':').append(item.get("reason"));
        }
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 稳定性验收：同一窗口连跑两次 dry-run，比对 stateHash 是否一致。
     *
     * <p>为什么需要它：回放只看 status 会把「APPLIED 但判定漂移」当成正常。
     * 同一份数据、同一份配置，两次预演的决策必须逐个一致；不一致说明判定依赖了
     * 时间、随机序或未固定排序，那种「结果看起来对」是不可复现的。
     * 借鉴 event-driven-replay-kernel 的 hash-verified replay。
     */
    public Map<String, Object> verifyStable(String sceneId, String fromText, String toText,
                                            List<String> eventTypes, List<String> statuses,
                                            Integer limit) {
        Map<String, Object> first = replay(sceneId, fromText, toText, eventTypes, statuses,
                MODE_DRY_RUN, limit, "verify-stable");
        Map<String, Object> second = replay(sceneId, fromText, toText, eventTypes, statuses,
                MODE_DRY_RUN, limit, "verify-stable");
        Object h1 = first.get("stateHash");
        Object h2 = second.get("stateHash");
        boolean stable = h1 != null && h1.equals(h2);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sceneId", sceneId);
        out.put("window", first.get("window"));
        out.put("scanned", first.get("scanned"));
        out.put("stateHashFirst", h1);
        out.put("stateHashSecond", h2);
        out.put("stable", stable);
        out.put("algorithm", first.get("stateHashAlgorithm"));
        if (!stable) {
            out.put("reason", "两次预演指纹不一致：判定依赖了时间/随机序或未固定排序，结果不可复现");
        }
        return out;
    }

    /** PENDING 是否已超过卡死阈值。阈值复用 EventLogDao 的常量，不另写一个数。 */
    static boolean isStuck(EventLogRow row) {
        if (row.updatedAt() == null) {
            return false;
        }
        Instant threshold = Instant.now().minus(EventLogDao.PENDING_TIMEOUT_MINUTES, ChronoUnit.MINUTES);
        return row.updatedAt().isBefore(threshold);
    }

    /**
     * 把 FAILED 事件解锁为 PENDING（K-01 确认）。
     *
     * <p>这是对写侧状态机的一次显式扩权，所以三道限制缺一不可：只认指定键、只从 FAILED 出发、
     * 每次调用都留审计。回放本身不做这件事——运维必须先明确表达"我要修这条"，
     * 再触发重投，两步分开才能事后追责。
     *
     * @return 出参：unlocked 表示是否真的改了一条
     * @throws BizException 40001 事件不存在或不是 FAILED
     */
    public Map<String, Object> resetFailed(String eventKey, String operator) {
        if (eventKey == null || eventKey.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "eventKey 不能为空");
        }
        String key = eventKey.trim();
        String before = eventLog.statusOf(key);
        if (before == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "事件 " + key + " 不存在");
        }
        boolean unlocked = eventLog.resetFailed(key);
        if (!unlocked) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "事件 " + key + " 当前 " + before + "，只有 FAILED 可以解锁");
        }
        if (audit != null) {
            audit.record("RESET_FAILED", null, null, null, "apply", 1, 1, operator,
                    "eventKey=" + key + " " + before + "->PENDING");
        }
        log.info("运维解锁失败事件 key={} operator={}", key, operator);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("eventKey", key);
        out.put("before", before);
        out.put("after", "PENDING");
        out.put("unlocked", true);
        return out;
    }

    // ---------------------------------------------------------------- 入参校验

    private static String normalizeMode(String mode) {
        String value = mode == null ? "" : mode.trim();
        if (MODE_DRY_RUN.equals(value) || MODE_APPLY.equals(value)) {
            return value;
        }
        throw new BizException(ErrorCode.PARAM_INVALID,
                "mode 只能是 " + MODE_DRY_RUN + " 或 " + MODE_APPLY + "，收到 " + mode);
    }

    private static Instant parseInstant(String text, String field) {
        if (text == null || text.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 不能为空");
        }
        try {
            return GraphAsOfFilter.parse(text);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 格式非法：" + e.getMessage());
        }
    }

    /** 窗口校验：to 必须晚于 from，跨度不超过 {@link #MAX_WINDOW_DAYS} 天。 */
    static void checkWindow(Instant from, Instant to) {
        if (!to.isAfter(from)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "to 必须晚于 from");
        }
        long days = Duration.between(from, to).toDays();
        if (days > MAX_WINDOW_DAYS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "回放窗口最多 " + MAX_WINDOW_DAYS + " 天，当前 " + days + " 天");
        }
    }

    private Set<String> validEventTypes(String sceneId, List<String> eventTypes) {
        Set<String> out = new LinkedHashSet<>();
        if (eventTypes == null || eventTypes.isEmpty()) {
            return out;
        }
        SceneModel scene = sceneTypes == null ? null : sceneTypes.sceneOrNull();
        List<String> known = new ArrayList<>();
        if (scene != null) {
            for (SceneModel.EventTypeDef def : scene.events()) {
                known.add(def.key());
            }
        }
        for (String raw : eventTypes) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String key = raw.trim();
            if (!known.isEmpty() && !known.contains(key)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "场景 " + sceneId + " 未声明事件类型 " + key + "，可选：" + String.join("/", known));
            }
            out.add(key);
        }
        return out;
    }

    private static List<String> normalizeStatuses(List<String> statuses) {
        List<String> out = new ArrayList<>();
        if (statuses == null || statuses.isEmpty()) {
            out.add("FAILED");
            return out;
        }
        for (String raw : statuses) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String status = raw.trim().toUpperCase(java.util.Locale.ROOT);
            if (!List.of("APPLIED", "FAILED", "PENDING").contains(status)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "statuses 只能是 APPLIED/FAILED/PENDING，收到 " + raw);
            }
            if (!out.contains(status)) {
                out.add(status);
            }
        }
        return out.isEmpty() ? List.of("FAILED") : out;
    }

    private static int normalizeLimit(Integer limit) {
        int value = limit == null ? DEFAULT_LIMIT : limit;
        return Math.max(1, Math.min(MAX_LIMIT, value));
    }

    private static Map<String, Object> skip(Map<String, Object> item, String reason) {
        item.put("decision", SKIPPED);
        item.put("reason", reason);
        return item;
    }

    private static String truncate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() <= 200 ? text : text.substring(0, 200);
    }

    /** 场景目录校验：场景不存在时 40001 并列出可选场景。 */
    public void checkScene(String sceneId) {
        GraphTypeCatalog catalog = sceneTypes == null ? null : sceneTypes.catalog();
        if (catalog == null) {
            return;
        }
        if (sceneId == null || sceneId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "sceneId 不能为空，当前场景：" + catalog.sceneId());
        }
        if (!sceneId.equals(catalog.sceneId())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "场景 " + sceneId + " 不在当前生效场景内，可选：" + catalog.sceneId());
        }
    }
}
