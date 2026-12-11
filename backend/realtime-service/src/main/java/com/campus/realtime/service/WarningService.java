package com.campus.realtime.service;

import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.core.model.DailyConsume;
import com.campus.realtime.core.model.WarningStatus;
import com.campus.realtime.core.rule.LowConsumeRule;
import com.campus.realtime.core.rule.RuleConfig;
import com.campus.realtime.core.rule.WarningCandidate;
import com.campus.realtime.domain.WarningEventRow;
import com.campus.realtime.repository.WarningRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 预警判定编排：判定（纯逻辑）→ Redis 去重 → 库唯一键幂等 → Kafka 事件 + WS 推送。
 *
 * <h3>三重保证「同学生同日最多推 1 次」（确认 Q-E）</h3>
 * <ol>
 *   <li><b>Redis SETNX</b> {@code warning:dedup:{sid}:{date}:{rule}}（TTL 25h）—— 第一道快筛，挡住日内重复判定；</li>
 *   <li><b>DB 唯一键</b> {@code uk_student_date_rule(student_id, biz_date, rule_code)} —— 不可绕过的正确性保证；</li>
 *   <li><b>事件幂等</b> —— 消费方按 {@code warningId} 去重（架构 §3.2 幂等约定）。</li>
 * </ol>
 * <p>Redis 不可用时<b>降级为只用数据库唯一键</b>（安全优先：宁可多查一次库，也不重复推送）。</p>
 */
@Service
public class WarningService {

    private static final Logger log = LoggerFactory.getLogger(WarningService.class);
    private static final Duration DEDUP_TTL = Duration.ofHours(25);

    private final RuleCache ruleCache;
    private final WarningRepository repository;
    private final StringRedisTemplate redis;
    private final WarningEventPublisher publisher;

    public WarningService(RuleCache ruleCache, WarningRepository repository,
                          StringRedisTemplate redis, WarningEventPublisher publisher) {
        this.ruleCache = ruleCache;
        this.repository = repository;
        this.redis = redis;
        this.publisher = publisher;
    }

    /**
     * 对单个学生在某业务日执行一次判定。
     *
     * @return 新创建的预警；若未命中或已推送过则返回 empty
     */
    public Optional<WarningEventRow> evaluateStudent(long studentId, String studentName, Long classId,
                                                     LocalDate bizDate, Map<LocalDate, DailyConsume> dailyMap) {
        RuleConfig cfg = ruleCache.lowConsumeRule();
        LowConsumeRule rule = new LowConsumeRule(cfg);
        Optional<WarningCandidate> hit = rule.evaluate(studentId, bizDate, dailyMap);
        if (hit.isEmpty()) {
            return Optional.empty();
        }
        WarningCandidate c = hit.get();

        if (isDuplicate(c.dedupKey())) {
            log.debug("预警去重命中（Redis）：{}", c.dedupKey());
            return Optional.empty();
        }

        WarningEventRow row = new WarningEventRow();
        row.setStudentId(studentId);
        row.setStudentName(studentName == null ? ("学生" + studentId) : studentName);
        row.setClassId(classId);
        row.setRuleCode(c.getRuleCode());
        row.setLevel(c.getLevel().name());
        row.setStatus(WarningStatus.PENDING.name());
        row.setOccurredAt(c.getOccurredAt() == null ? LocalDateTime.now() : c.getOccurredAt());
        row.setBizDate(c.getBizDate());
        // 主体与日桶：与轨迹告警共用同一个唯一键 uk_subject_bucket_rule。
        // 不填的话新唯一键上这一行是 ('','') —— 全校所有消费告警会互相顶掉，只留一条。
        row.setSubjectType("STUDENT");
        row.setSubjectId(String.valueOf(studentId));
        row.setBucket(TrajectoryWarningService.dayBucket(c.getBizDate()));
        row.setDetailJson(c.toDetailJson());

        Long id;
        try {
            id = repository.insertIgnore(row);
        } catch (DataAccessException e) {
            log.error("预警落库失败 studentId={} rule={} err={}", studentId, c.getRuleCode(), e.getMessage());
            return Optional.empty();
        }
        if (id == null) {
            // 数据库唯一键已存在：说明当天已推送过，直接返回（不重复发事件）
            log.debug("预警去重命中（DB 唯一键）：student={} date={}", studentId, bizDate);
            markDedup(c.dedupKey());
            return Optional.empty();
        }
        row.setId(id);
        row.setVersion(0);
        markDedup(c.dedupKey());

        // 对外只发 Kafka（ADR-18：本服务不持有 WebSocket）
        publisher.publishWarning(row);
        log.info("预警命中 studentId={} date={} amounts={} warningId={}", studentId, bizDate, c.getAmounts(), id);
        return Optional.of(row);
    }

    private boolean isDuplicate(String key) {
        try {
            Boolean first = redis.opsForValue().setIfAbsent(key, "1", DEDUP_TTL);
            return Boolean.FALSE.equals(first);
        } catch (RuntimeException e) {
            log.warn("Redis 不可用，降级为仅依赖数据库唯一键去重: {}", e.getMessage());
            return false;  // 安全降级：交给 DB 唯一键兜底
        }
    }

    private void markDedup(String key) {
        try {
            redis.opsForValue().set(key, "1", DEDUP_TTL);
        } catch (RuntimeException ignore) {
            // 去重键写失败不影响主流程（DB 唯一键已保证）
        }
    }

    /** 预警跟进（ADR-16 状态机：PENDING→FOLLOWING；CLOSED 不可再跟进 → 40005）。 */
    public WarningEventRow follow(long warningId, long counselorId, String remark, LocalDateTime nextFollowAt, int version) {
        WarningEventRow row = requireWarning(warningId);
        WarningStatus from = WarningStatus.of(row.getStatus());
        if (!from.canTransitTo(WarningStatus.FOLLOWING)) {
            throw new BizException(ErrorCode.STATE_ILLEGAL, "预警已关闭，不可再跟进");
        }
        int updated = repository.transit(warningId, from.name(), WarningStatus.FOLLOWING.name(), version);
        if (updated == 0) {
            throw new BizException(ErrorCode.STATE_ILLEGAL, "版本冲突或状态已变更，请刷新后重试");
        }
        repository.insertFollowUp(warningId, counselorId, remark, nextFollowAt);
        return requireWarning(warningId);
    }

    /** 预警关闭（PENDING/FOLLOWING → CLOSED；已 CLOSED 返回 40005）。 */
    public WarningEventRow close(long warningId, String remark, int version) {
        WarningEventRow row = requireWarning(warningId);
        WarningStatus from = WarningStatus.of(row.getStatus());
        if (!from.canTransitTo(WarningStatus.CLOSED)) {
            throw new BizException(ErrorCode.STATE_ILLEGAL, "预警已关闭");
        }
        int updated = repository.transit(warningId, from.name(), WarningStatus.CLOSED.name(), version);
        if (updated == 0) {
            throw new BizException(ErrorCode.STATE_ILLEGAL, "版本冲突或状态已变更，请刷新后重试");
        }
        if (remark != null && !remark.isBlank()) {
            repository.insertFollowUp(warningId, 0L, "[关闭] " + remark, null);
        }
        return requireWarning(warningId);
    }

    public WarningEventRow requireWarning(long warningId) {
        WarningEventRow row = repository.findById(warningId);
        if (row == null) {
            throw new BizException(ErrorCode.WARNING_NOT_FOUND);
        }
        row.setFollowUps(repository.listFollowUps(warningId));
        return row;
    }

    /** 供接口返回的 detail 字段（从 detailJson 解析，避免前端二次解析）。 */
    public Map<String, Object> detailOf(WarningEventRow row) {
        Map<String, Object> detail = new LinkedHashMap<>();
        String json = row.getDetailJson();
        if (json == null) {
            return detail;
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> parsed = new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Map.class);
            detail.putAll(parsed);
        } catch (Exception ignore) {
            detail.put("raw", json);
        }
        return detail;
    }

    /** 列表分页（Controller 直接复用，保持范围过滤与仓储解耦）。 */
    public java.util.List<WarningEventRow> page(String status, String level, Long classId, Long studentId, int offset, int size) {
        return repository.page(status, level, classId, studentId, offset, size);
    }

    public long count(String status, String level, Long classId, Long studentId) {
        return repository.count(status, level, classId, studentId);
    }
}

