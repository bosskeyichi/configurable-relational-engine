package com.campus.graph.position;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把位置源产出的 {@link PositionFix} 组织成 location-service 场景的 POSITION_REPORT 载荷。
 *
 * <p>为什么字段映射写在这里而不是全交给配置：payload 字段清单已经在
 * scenes/location-service.json 里声明，这里只按声明顺序填值。字段名写死一处，
 * 改名时编译期或测试会立刻发现，比让配置字符串在运行时静默失配安全。
 *
 * <p>reportGapSeconds 由相邻两条上报的时间差算：它的语义是"距上次上报多久"，
 * 由上报方记录最准；让消费侧从两次写入反推，会在丢包时算出偏大的值。
 */
public final class PositionReportBridge {

    public static final String EVENT_KEY = "POSITION_REPORT";

    private static final Logger log = LoggerFactory.getLogger(PositionReportBridge.class);

    private final PositionEventDispatcher dispatcher;
    private final Map<String, Instant> lastReportAt = new LinkedHashMap<>();

    public PositionReportBridge(PositionEventDispatcher dispatcher) {
        if (dispatcher == null) {
            throw new IllegalArgumentException("事件分派口不能为空");
        }
        this.dispatcher = dispatcher;
    }

    /** 把一条位置记录转成载荷并交给分派口。单条失败只记 WARN，不打断整条取数链路。 */
    public Map<String, Object> report(PositionFix fix) {
        if (fix == null) {
            throw new IllegalArgumentException("位置记录不能为空");
        }
        Map<String, Object> payload = toPayload(fix, lastReportAt.get(fix.deviceId()));
        lastReportAt.put(fix.deviceId(), fix.reportedAt());
        try {
            dispatcher.dispatch(EVENT_KEY, payload);
        } catch (RuntimeException e) {
            // 位置是高频流：一条失败就抛出去，后面同一批里的记录会跟着丢
            log.warn("位置上报落图失败 deviceId={} reportedAt={}：{}",
                    fix.deviceId(), fix.reportedAt(), e.getMessage());
        }
        return payload;
    }

    /** 纯转换，无副作用，便于单测直接断言语料。 */
    public static Map<String, Object> toPayload(PositionFix fix, Instant previousReportAt) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deviceId", fix.deviceId());
        out.put("courierId", fix.courierId());
        out.put("lng", fix.lng());
        out.put("lat", fix.lat());
        out.put("speedMps", fix.speedMps());
        out.put("accuracyM", fix.accuracyM());
        out.put("reportGapSeconds", gapSeconds(fix.reportedAt(), previousReportAt));
        out.put("batteryPct", fix.batteryPct());
        out.put("reportedAt", fix.reportedAt().toString());
        return out;
    }

    /**
     * 载荷字段名清单，供场景配置对账用。
     *
     * <p>与 {@link #toPayload} 手工保持一致：这里用 Map 的实际 key 推导，
     * 避免再维护一份字符串常量——两份常量必然有一份先过期。
     */
    public static java.util.Set<String> payloadFieldNames() {
        PositionFix sample = new PositionFix("DV0", "CO0", 0d, 0d, 0d, 0, 0d,
                Instant.EPOCH);
        return toPayload(sample, null).keySet();
    }

    private static int gapSeconds(Instant current, Instant previous) {
        if (previous == null) {
            return 0;
        }
        long seconds = current.getEpochSecond() - previous.getEpochSecond();
        return (int) Math.max(0L, seconds);
    }
}
