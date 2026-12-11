package com.campus.graph.dao;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * 重复投递计数：内存累加 + 定时落分钟桶（第五轮 §2.2 选型）。
 *
 * <p>为什么不直接给 event_log 加 dup 列：重复投递是投递热路径，每次撞唯一键都写一次库
 * 会把一张读多写少的审计表变成写热点，幂等快路径的意义也就没了。
 *
 * <p>为什么不每次 INSERT 一条流水：表会按投递次数增长，与事件量脱钩。
 *
 * <p>已知损失：进程重启丢最后一个桶。这是审计派生数据，不参与正确性判定，可以接受。
 */
@Repository
public class EventDupCountDao {

    private static final Logger log = LoggerFactory.getLogger(EventDupCountDao.class);

    /** 分钟桶精度：60 秒。与设计 §2.2 一致。 */
    public static final int BUCKET_SECONDS = 60;

    private final JdbcTemplate jdbc;
    /** 键为 sceneId|eventType|bucketEpochSecond，值为该桶累计次数 */
    private final Map<String, LongAdder> pending = new ConcurrentHashMap<>();

    public EventDupCountDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 记一次重复投递。只做内存累加，不碰库——它在投递热路径上。 */
    public void record(String sceneId, String eventType) {
        String bucket = String.valueOf(Instant.now().getEpochSecond() / BUCKET_SECONDS * BUCKET_SECONDS);
        // 内存键含租户：不同租户的同一场景同一分钟不能并成一条计数
        String tenant = com.campus.graph.engine.TenantContext.currentOrDefault();
        pending.computeIfAbsent(tenant + "|" + key(sceneId, eventType, bucket),
                k -> new LongAdder()).increment();
    }

    /** 把内存计数刷进分钟桶。定时触发，也可在测试里手动调用。 */
    @Scheduled(fixedDelay = 60_000L)
    public void flush() {
        if (pending.isEmpty()) {
            return;
        }
        Map<String, Long> snapshot = new LinkedHashMap<>();
        for (Map.Entry<String, LongAdder> e : pending.entrySet()) {
            long sum = e.getValue().sumThenReset();
            if (sum > 0) {
                snapshot.put(e.getKey(), sum);
            }
        }
        for (Map.Entry<String, Long> e : snapshot.entrySet()) {
            // 键格式：tenant|scene|eventType|bucket，按 4 段切；只切 3 段会把租户段落进 scene
            String[] parts = e.getKey().split("\\|", 4);
            if (parts.length < 4) {
                continue;
            }
            Timestamp bucket = Timestamp.from(Instant.ofEpochSecond(Long.parseLong(parts[3])));
            try {
                // 先 UPDATE 再 INSERT：MySQL 与 H2(MODE=MySQL) 都可跑，
                // 不用 ON DUPLICATE KEY 是因为 VALUES() 函数在两个库里的语义与支持度不一致
                int updated = jdbc.update("UPDATE event_dup_count SET cnt = cnt + ? "
                        + "WHERE tenant_id = ? AND scene_id = ? AND event_type = ? AND minute_bucket = ?",
                        e.getValue(), parts[0], parts[1], parts[2], bucket);
                if (updated == 0) {
                    jdbc.update("INSERT INTO event_dup_count "
                                    + "(tenant_id, scene_id, event_type, minute_bucket, cnt) VALUES (?,?,?,?,?)",
                            parts[0], parts[1], parts[2], bucket, e.getValue());
                }
            } catch (Exception ex) {
                // 落桶失败只丢这一批审计计数，不能反过来影响投递
                log.warn("写 event_dup_count 失败 key={}：{}", e.getKey(), ex.getMessage());
            }
        }
    }

    /** 窗口内的重复投递总数。 */
    public long count(String sceneId, Instant from, Instant to) {
        List<Object> args = new java.util.ArrayList<>();
        StringBuilder sb = new StringBuilder("WHERE 1=1");
        sb.append(" AND tenant_id = ?");
        args.add(com.campus.graph.engine.TenantContext.get());
        if (sceneId != null && !sceneId.isBlank()) {
            sb.append(" AND scene_id = ?");
            args.add(sceneId);
        }
        if (from != null) {
            sb.append(" AND minute_bucket >= ?");
            args.add(Timestamp.from(from.truncatedTo(ChronoUnit.MINUTES)));
        }
        if (to != null) {
            sb.append(" AND minute_bucket <= ?");
            args.add(Timestamp.from(to));
        }
        Long n = jdbc.queryForObject("SELECT COALESCE(SUM(cnt), 0) FROM event_dup_count " + sb,
                Long.class, args.toArray());
        return n == null ? 0L : n;
    }

    /** 按事件类型拆分的重复投递，供面板定位是哪类事件在被重复投递。 */
    public List<Map<String, Object>> byEventType(String sceneId, Instant from, Instant to, int limit) {
        List<Object> args = new java.util.ArrayList<>();
        StringBuilder sb = new StringBuilder("WHERE 1=1");
        sb.append(" AND tenant_id = ?");
        args.add(com.campus.graph.engine.TenantContext.get());
        if (sceneId != null && !sceneId.isBlank()) {
            sb.append(" AND scene_id = ?");
            args.add(sceneId);
        }
        if (from != null) {
            sb.append(" AND minute_bucket >= ?");
            args.add(Timestamp.from(from.truncatedTo(ChronoUnit.MINUTES)));
        }
        if (to != null) {
            sb.append(" AND minute_bucket <= ?");
            args.add(Timestamp.from(to));
        }
        return jdbc.query("SELECT event_type, SUM(cnt) AS cnt FROM event_dup_count " + sb
                        + " GROUP BY event_type ORDER BY cnt DESC LIMIT ?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("eventType", rs.getString("event_type"));
                    m.put("count", rs.getLong("cnt"));
                    return m;
                }, appendLimit(args, limit));
    }

    private Object[] appendLimit(List<Object> args, int limit) {
        args.add(Math.max(1, limit));
        return args.toArray();
    }

    private String key(String sceneId, String eventType, String bucket) {
        return (sceneId == null ? "" : sceneId) + "|" + (eventType == null ? "" : eventType) + "|" + bucket;
    }
}
