package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.dao.EventDupCountDao;
import com.campus.graph.dao.EventLogDao;
import com.campus.graph.dao.GraphResultDao;
import com.campus.graph.domain.EventLogRow;
import com.campus.graph.dto.PageResult;
import com.campus.graph.engine.GraphSceneTypes;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 审计查询（docs/API契约.md §4.12）。
 *
 * <p>只读：全部方法只发 SELECT，不碰幂等状态机的任何写路径。审计是旁路观察，
 * 与"谁写了图"是两件事，混在一起后出问题分不清原因。
 *
 * <p><b>成功率口径</b>：分母只算同步尝试里成功与失败两组，<b>不含重复投递</b>。
 * 幂等正常工作时重复投递是预期行为（上游 at-least-once），把它算进分母会把成功率
 * 压到 1% 这种毫无意义的数字；重复投递单独计数展示。
 */
@Service
public class AuditService {

    /** size 上限，与契约 §4.12 一致 */
    private static final int MAX_SIZE = 200;
    private static final int DEFAULT_SIZE = 50;
    /** byEventType 段最多给多少种事件类型，防止类型爆炸把响应撑大 */
    private static final int MAX_EVENT_TYPES = 50;

    private final EventLogDao eventLogDao;
    private final GraphResultDao resultDao;
    private final EventDupCountDao dupCountDao;
    private final GraphSceneTypes sceneTypes;

    public AuditService(EventLogDao eventLogDao, GraphResultDao resultDao,
                        EventDupCountDao dupCountDao, GraphSceneTypes sceneTypes) {
        this.eventLogDao = eventLogDao;
        this.resultDao = resultDao;
        this.dupCountDao = dupCountDao;
        this.sceneTypes = sceneTypes;
    }

    /** 汇总：五类事件计数 + 同步两组计数 + 按事件类型明细。 */
    public Map<String, Object> summary(String sceneId, String from, String to) {
        Window window = window(from, to);
        Map<String, Long> counts = eventLogDao.summaryCounts(sceneId, window.from, window.to);
        Map<String, Object> events = new LinkedHashMap<>(counts);
        // 重复投递单独一路：它不影响成功率，也不属于事件状态机的任何一种状态
        events.put("duplicates", dupCountDao.count(sceneId, window.from, window.to));
        Map<String, Long> syncCounts = resultDao.syncCounts(sceneId, window.from, window.to);
        Map<String, Object> sync = new LinkedHashMap<>(syncCounts);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sceneId", sceneId);
        out.put("from", window.from == null ? null : window.from.toString());
        out.put("to", window.to == null ? null : window.to.toString());
        out.put("events", events);
        out.put("sync", sync);
        out.put("successRate", successRate(syncCounts));
        out.put("byEventType", eventLogDao.summaryByEventType(sceneId, window.from, window.to, MAX_EVENT_TYPES));
        out.put("dupByEventType", dupCountDao.byEventType(sceneId, window.from, window.to, MAX_EVENT_TYPES));
        return out;
    }

    /**
     * 同步成功率：{@code success / (success + failure)}。
     *
     * <p>分母不含重复投递。没有任何同步尝试时返回 null 而不是 0——0% 会让人以为全失败，
     * 而实际是"这段时间没跑过同步"。
     */
    Double successRate(Map<String, Long> sync) {
        long success = sync.getOrDefault("success", 0L);
        long failure = sync.getOrDefault("failure", 0L);
        long attempts = success + failure;
        if (attempts == 0L) {
            // null 而不是 0：0% 会被读成"全失败"，实际是"这段时间没有同步尝试"
            return null;
        }
        return (double) success / attempts;
    }

    /** 事件分页。 */
    public PageResult<EventLogRow> events(String sceneId, String from, String to, String eventType,
                                          String status, Integer page, Integer size) {
        Window window = window(from, to);
        Paging paging = paging(page, size);
        long total = eventLogDao.countEvents(sceneId, window.from, window.to, eventType, status);
        List<EventLogRow> items = eventLogDao.pageEvents(sceneId, window.from, window.to, eventType,
                status, paging.page, paging.size);
        return new PageResult<>(paging.page, paging.size, total, paging.clamped, items);
    }

    /** 同步审计分页。 */
    public PageResult<Map<String, Object>> sync(String sceneId, String from, String to, String op,
                                                Boolean success, Integer page, Integer size) {
        Window window = window(from, to);
        Paging paging = paging(page, size);
        long total = resultDao.countSync(sceneId, window.from, window.to, op, success);
        List<Map<String, Object>> items = resultDao.pageSync(sceneId, window.from, window.to, op, success,
                paging.page, paging.size);
        return new PageResult<>(paging.page, paging.size, total, paging.clamped, items);
    }

    /** 重复投递明细：按事件类型分组。 */
    public Map<String, Object> duplicates(String sceneId, String from, String to) {
        Window window = window(from, to);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sceneId", sceneId);
        out.put("from", window.from == null ? null : window.from.toString());
        out.put("to", window.to == null ? null : window.to.toString());
        out.put("total", dupCountDao.count(sceneId, window.from, window.to));
        out.put("items", dupCountDao.byEventType(sceneId, window.from, window.to, MAX_EVENT_TYPES));
        return out;
    }

    // ------------------------------------------------------------ 入参口径

    /** size 收敛与 page 归一。超上限不报错而是收敛并标记，保证接口可用性。 */
    private Paging paging(Integer page, Integer size) {
        int p = page == null || page < 1 ? 1 : page;
        int raw = size == null || size < 1 ? DEFAULT_SIZE : size;
        boolean clamped = raw > MAX_SIZE;
        int s = Math.min(raw, MAX_SIZE);
        return new Paging(p, s, clamped);
    }

    /**
     * 时间窗解析。
     *
     * <p>只接受带偏移的 ISO-8601：不带偏移的时间在跨时区部署里指向不同时刻，
     * 按本地时区猜会把"查了哪段时间"变成不可复现的事。
     */
    private Window window(String from, String to) {
        Instant f = parse(from, "from");
        Instant t = parse(to, "to");
        if (f != null && t != null && f.isAfter(t)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "from 不能晚于 to");
        }
        return new Window(f, t);
    }

    private Instant parse(String text, String field) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return java.time.OffsetDateTime.parse(text.trim()).toInstant();
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    field + " 需为 ISO-8601 带时区偏移的时间，例如 2026-11-20T00:00:00+08:00，收到 " + text);
        }
    }

    private record Window(Instant from, Instant to) {
    }

    private record Paging(int page, int size, boolean clamped) {
    }
}
