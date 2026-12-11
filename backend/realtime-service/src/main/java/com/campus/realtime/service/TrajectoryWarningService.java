package com.campus.realtime.service;

import com.campus.realtime.core.model.WarningLevel;
import com.campus.realtime.core.model.WarningStatus;
import com.campus.realtime.core.rule.TrajectoryWarningCandidate;
import com.campus.realtime.domain.WarningEventRow;
import com.campus.realtime.repository.WarningRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 轨迹告警落库（docs/第六轮时空轨迹异常检测设计.md §2 与 §6.3，K-05/K-07 确认）。
 *
 * <p>为什么单开一个 service 而不是往 {@link WarningService} 里加方法：那条链路的口径
 * （学生 + 业务日 + 消费规则）是对齐过确认 Q-E 的，混进"骑手 + 小时桶 + 轨迹证据"会让
 * 同一个类承担两种去重语义，读的人再也说不清"这个唯一键到底代表什么"。
 *
 * <h3>去重三层，与消费告警同一套结构</h3>
 * <ol>
 *   <li><b>Redis SETNX</b> {@code warning:dedup:trajectory:{subjectId}:{bucket}:{rule}}，TTL 25h；</li>
 *   <li><b>DB 唯一键</b> {@code uk_subject_bucket_rule(subject_type, subject_id, bucket, rule_code)}——
 *       不可绕过的正确性保证；</li>
 *   <li><b>事件幂等</b>：下游按 warningId 去重。</li>
 * </ol>
 *
 * <h3>桶的粒度是小时，不是分钟</h3>
 * 偏离持续 20 分钟会产生 20 条分钟级告警，运营只想要一条"持续偏离"。
 * 桶串带自描述前缀（{@code H:yyyyMMddHH} / {@code D:yyyy-MM-dd}），
 * 同一个唯一键就能同时表达日桶与小时桶，且一眼看得出粒度。
 *
 * <h3>K-07 隐私</h3>
 * 落库的 detail 只含 10 个采样点（候选类已截断）与围栏/偏离/速度的聚合量，
 * <b>不含姓名、手机号、证件号</b>；{@code subjectId} 用图上的业务 id（{@code CR:1001}）。
 * 轨迹原文不落这张表：连续位置比单点更敏感，要复核原图得去位置源或 Kafka。
 */
@Service
public class TrajectoryWarningService {

    private static final Logger log = LoggerFactory.getLogger(TrajectoryWarningService.class);
    private static final Duration DEDUP_TTL = Duration.ofHours(25);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /** 小时桶：与 dedupKey 的 KEY_TIME 同一格式，两边对不齐就会出现"判定说不重复、库里插两条"。 */
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("yyyyMMddHH")
            .withZone(ZONE);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final WarningRepository repository;
    private final StringRedisTemplate redis;
    private final WarningEventPublisher publisher;
    private final ObjectMapper mapper;

    public TrajectoryWarningService(WarningRepository repository, StringRedisTemplate redis,
                                    WarningEventPublisher publisher, ObjectMapper mapper) {
        this.repository = repository;
        this.redis = redis;
        this.publisher = publisher;
        this.mapper = mapper;
    }

    /**
     * 落一条轨迹告警。命中唯一键或 Redis 去重时返回 empty。
     *
     * @return 新创建的告警行；重复则 empty
     */
    public Optional<WarningEventRow> persist(TrajectoryWarningCandidate candidate) {
        if (candidate == null) {
            return Optional.empty();
        }
        String bucket = bucketOf(candidate);
        String dedupKey = "warning:dedup:trajectory:" + candidate.getSubjectId() + ":" + bucket
                + ":" + candidate.getRuleCode();
        if (isDuplicate(dedupKey)) {
            log.debug("轨迹告警去重命中（Redis）：{}", dedupKey);
            return Optional.empty();
        }

        WarningEventRow row = new WarningEventRow();
        row.setSubjectType(subjectTypeOf(candidate));
        row.setSubjectId(candidate.getSubjectId());
        row.setBucket(bucket);
        // 主体是骑手时 student_id 必须为 null：填 0 会让"学生消费告警"的列表多出一批假学生
        row.setStudentId(null);
        row.setStudentName(null);
        row.setClassId(null);
        row.setRuleCode(candidate.getRuleCode());
        row.setLevel(levelOf(candidate));
        row.setStatus(WarningStatus.PENDING.name());
        row.setOccurredAt(toLocal(candidate.getOccurredAt()));
        row.setBizDate(toLocal(candidate.getOccurredAt()).toLocalDate());
        row.setDetailJson(detailJson(candidate));

        Long id;
        try {
            id = repository.insertIgnore(row);
        } catch (DataAccessException e) {
            log.error("轨迹告警落库失败 subject={} rule={} err={}",
                    candidate.getSubjectId(), candidate.getRuleCode(), e.getMessage());
            return Optional.empty();
        }
        if (id == null) {
            log.debug("轨迹告警去重命中（DB 唯一键）：subject={} bucket={} rule={}",
                    candidate.getSubjectId(), bucket, candidate.getRuleCode());
            markDedup(dedupKey);
            return Optional.empty();
        }
        row.setId(id);
        row.setVersion(0);
        markDedup(dedupKey);
        publisher.publishWarning(row);
        log.info("轨迹告警命中 subject={} rule={} bucket={} warningId={}",
                candidate.getSubjectId(), candidate.getRuleCode(), bucket, id);
        return Optional.of(row);
    }

    /**
     * 去重桶。轨迹一律按小时桶，与 {@code TrajectoryAnomalyRule} 生成 dedupKey 用的
     * {@code KEY_TIME} 同一格式：判定侧说"这小时已报过"和落库侧的唯一键必须是同一个值。
     */
    public static String bucketOf(TrajectoryWarningCandidate candidate) {
        Instant at = candidate.getOccurredAt() == null ? Instant.now() : candidate.getOccurredAt();
        return "H:" + HOUR.format(at);
    }

    /** 学生消费告警用的日桶，与旧口径 {@code biz_date} 等价，便于同一张表统一表达。 */
    public static String dayBucket(LocalDate date) {
        return "D:" + DAY.format(date);
    }

    private static String subjectTypeOf(TrajectoryWarningCandidate candidate) {
        String type = candidate.getSubjectType();
        return type == null || type.isBlank() ? "COURIER" : type;
    }

    private static String levelOf(TrajectoryWarningCandidate candidate) {
        return WarningLevel.of(candidate.getLevel()).name();
    }

    private static LocalDateTime toLocal(Instant instant) {
        Instant at = instant == null ? Instant.now() : instant;
        return LocalDateTime.ofInstant(at, ZONE);
    }

    /**
     * 落库明细。字段名与设计 §2 的出参一致，唯一差别是没有 {@code warningId}
     * （它是主键，落库前还不存在）。
     *
     * <p>只放采样点与聚合量：{@code evidence.points} 已由候选类截断到 10 条，
     * 这里不再二次采样——两处都采会让人以为漏点。
     */
    String detailJson(TrajectoryWarningCandidate c) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("subjectType", subjectTypeOf(c));
        detail.put("subjectId", c.getSubjectId());
        detail.put("scorer", c.getScorer());
        detail.put("dedupKey", c.getDedupKey());
        detail.put("window", windowOf(c));
        if (c.getGeofence() != null) {
            Map<String, Object> fence = new LinkedHashMap<>();
            fence.put("fenceCode", c.getGeofence().fenceCode());
            fence.put("centerLng", c.getGeofence().centerLng());
            fence.put("centerLat", c.getGeofence().centerLat());
            fence.put("radiusM", c.getGeofence().radiusM());
            detail.put("geofence", fence);
        }
        if (c.getDeviation() != null) {
            Map<String, Object> dev = new LinkedHashMap<>();
            dev.put("maxDistanceM", c.getDeviation().maxDistanceM());
            dev.put("pointsOut", c.getDeviation().pointsOut());
            dev.put("thresholdM", c.getDeviation().thresholdM());
            detail.put("deviation", dev);
        }
        if (c.getSpeed() != null) {
            Map<String, Object> speed = new LinkedHashMap<>();
            speed.put("maxSpeedMps", c.getSpeed().maxSpeedMps());
            speed.put("thresholdMps", c.getSpeed().thresholdMps());
            speed.put("suspectedDrift", c.getSpeed().suspectedDrift());
            detail.put("speed", speed);
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("points", pointsOf(c));
        evidence.put("source", c.getSource());
        evidence.put("sourceDetail", c.getSourceDetail());
        detail.put("evidence", evidence);
        try {
            return mapper.writeValueAsString(detail);
        } catch (Exception e) {
            log.warn("轨迹告警明细序列化失败，降级为最小字段：{}", e.getMessage());
            return "{\"subjectId\":\"" + c.getSubjectId() + "\",\"scorer\":\"" + c.getScorer() + "\"}";
        }
    }

    private static Map<String, Object> windowOf(TrajectoryWarningCandidate c) {
        Map<String, Object> window = new LinkedHashMap<>();
        window.put("from", c.getWindowFrom() == null ? null : c.getWindowFrom().toString());
        window.put("to", c.getWindowTo() == null ? null : c.getWindowTo().toString());
        return window;
    }

    private static java.util.List<Map<String, Object>> pointsOf(TrajectoryWarningCandidate c) {
        java.util.List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (TrajectoryWarningCandidate.Point p : c.getEvidencePoints()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lng", p.lng());
            m.put("lat", p.lat());
            m.put("at", p.at() == null ? null : p.at().toString());
            if (p.speedMps() != null) {
                m.put("speedMps", p.speedMps());
            }
            out.add(m);
        }
        return out;
    }

    private boolean isDuplicate(String key) {
        try {
            Boolean first = redis.opsForValue().setIfAbsent(key, "1", DEDUP_TTL);
            return Boolean.FALSE.equals(first);
        } catch (RuntimeException e) {
            // Redis 不可用降级为只用 DB 唯一键：安全优先，宁可多查一次库也不重复推送
            log.warn("Redis 不可用，轨迹告警降级为仅依赖数据库唯一键: {}", e.getMessage());
            return false;
        }
    }

    private void markDedup(String key) {
        try {
            redis.opsForValue().set(key, "1", DEDUP_TTL);
        } catch (RuntimeException ignore) {
            // 去重键写失败不影响主流程（DB 唯一键已保证）
        }
    }
}
