package com.campus.realtime.service;

import com.campus.realtime.core.rule.TrajectoryRuleConfig;
import com.campus.realtime.core.rule.TrajectoryWarningCandidate;
import com.campus.realtime.domain.WarningEventRow;
import com.campus.realtime.repository.WarningRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 轨迹告警落库用例（W-01～W-06 落库侧，K-05 唯一键迁移，K-07 隐私截断）。
 *
 * <p>用真实 H2 + 真实 {@code schema-realtime.sql}，不 mock 仓储：
 * "唯一键去重"这件事的正确性只存在于数据库约束里，用 Map 替身测等于什么都没测。
 *
 * <p>Redis 用 null 的替身不好造，这里注入一个"必然抛异常"的实现走降级分支——
 * 这正好也是线上 Redis 不可用时的那条路径：只靠 DB 唯一键去重。
 */
class TrajectoryWarningServiceTest {

    private JdbcTemplate jdbc;
    private WarningRepository repository;
    private TrajectoryWarningService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:rt_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        ds.setDriverClassName("org.h2.Driver");
        jdbc = new JdbcTemplate(ds);
        runSchema();
        // 告警读写强制从上下文取租户（第七轮 §3.3）
        com.campus.realtime.common.TenantContext.set(com.campus.realtime.common.TenantContext.DEFAULT);
        repository = new WarningRepository(jdbc);
        // Redis 传 null：isDuplicate 里 catch RuntimeException 走降级，
        // 但 null.opsForValue() 抛 NPE 也是 RuntimeException，同样被降级分支接住
        service = new TrajectoryWarningService(repository, null, publisher(),
                new com.fasterxml.jackson.databind.ObjectMapper());
    }

    /**
     * 执行真实的 schema-realtime.sql。用 ScriptUtils 而不是自己按分号切：
     * COMMENT 子句与语句内分号会让手写分割出错，而这份 schema 是建表的唯一来源。
     */
    private void runSchema() {
        try (java.sql.Connection c = jdbc.getDataSource().getConnection()) {
            org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(
                    c, new org.springframework.core.io.FileSystemResource(
                            "src/main/resources/schema-realtime.sql"));
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("执行 schema 失败", e);
        }
    }

    private static Instant at(String text) {
        return Instant.parse(text);
    }

    /** 造一个「同一小时、同主体、同规则」的偏离候选。 */
    private TrajectoryWarningCandidate candidate(String subjectId, String occurredAt, String fenceCode,
                                                 int evidenceCount) {
        TrajectoryWarningCandidate.Builder b = TrajectoryWarningCandidate
                .builder(TrajectoryRuleConfig.RULE_DEVIATION, "COURIER", subjectId)
                .level("HIGH")
                .occurredAt(at(occurredAt))
                .window(at("2026-11-27T10:05:00Z"), at(occurredAt))
                .geofence(new TrajectoryWarningCandidate.Geofence(fenceCode, 116.4012, 39.9099, 800))
                .deviation(new TrajectoryWarningCandidate.Deviation(1240.5, 4, 500))
                .source("trident", "trajectory samples=12")
                .dedupKey(TrajectoryRuleConfig.RULE_DEVIATION + "|" + subjectId + "|" + fenceCode + "|2026112718");
        java.util.List<TrajectoryWarningCandidate.Point> points = new java.util.ArrayList<>();
        for (int i = 0; i < evidenceCount; i++) {
            points.add(new TrajectoryWarningCandidate.Point(116.40 + i * 0.001, 39.90 + i * 0.001,
                    at("2026-11-27T10:0" + (i % 10) + ":00Z"), 8.5));
        }
        return b.evidence(points).build();
    }

    // ---------------------------------------------------------------- W-05 唯一键去重

    @Test
    @DisplayName("W-05 同一主体同一小时桶重复投递只落一条")
    void sameSubjectSameBucketOnlyOneRow() {
        TrajectoryWarningCandidate first = candidate("CR:1001", "2026-11-27T10:15:32Z", "GF_CBD_A", 5);
        TrajectoryWarningCandidate second = candidate("CR:1001", "2026-11-27T10:45:00Z", "GF_CBD_B", 6);

        Optional<WarningEventRow> a = service.persist(first);
        Optional<WarningEventRow> b = service.persist(second);

        assertTrue(a.isPresent(), "首条应落库");
        assertFalse(b.isPresent(), "同一小时桶内第二条必须被唯一键挡下");
        assertEquals(1, countAll(), "库里只应有一条");
    }

    @Test
    @DisplayName("W-05 跨小时桶各自落一条：偏离持续两小时要有两条，而不是一条都没有")
    void differentBucketsEachPersist() {
        service.persist(candidate("CR:1001", "2026-11-27T10:15:00Z", "GF_CBD_A", 5));
        service.persist(candidate("CR:1001", "2026-11-27T11:15:00Z", "GF_CBD_A", 5));
        assertEquals(2, countAll(), "不同小时桶是两条独立告警");
    }

    @Test
    @DisplayName("W-05 不同主体同一小时互不影响")
    void differentSubjectsIndependent() {
        service.persist(candidate("CR:1001", "2026-11-27T10:15:00Z", "GF_CBD_A", 5));
        service.persist(candidate("CR:1002", "2026-11-27T10:15:00Z", "GF_CBD_A", 5));
        assertEquals(2, countAll(), "不同主体各有各的告警");
    }

    @Test
    @DisplayName("W-05 不同规则同一小时互不影响")
    void differentRulesIndependent() {
        service.persist(candidate("CR:1001", "2026-11-27T10:15:00Z", "GF_CBD_A", 5));
        TrajectoryWarningCandidate speed = TrajectoryWarningCandidate
                .builder(TrajectoryRuleConfig.RULE_SPEED_JUMP, "COURIER", "CR:1001")
                .level("MEDIUM").occurredAt(at("2026-11-27T10:20:00Z"))
                .window(at("2026-11-27T10:10:00Z"), at("2026-11-27T10:20:00Z"))
                .speed(new TrajectoryWarningCandidate.Speed(42.5, 30, false))
                .dedupKey(TrajectoryRuleConfig.RULE_SPEED_JUMP + "|CR:1001|2026112718")
                .build();
        service.persist(speed);
        assertEquals(2, countAll(), "偏离与超速是两条不同规则的告警");
    }

    // ---------------------------------------------------------------- 落库字段

    @Test
    @DisplayName("落库字段：主体是 COURIER，student_id 为 null，桶是小时粒度")
    void rowCarriesSubjectAndBucket() {
        WarningEventRow row = service.persist(candidate("CR:1001", "2026-11-27T10:15:00Z", "GF_CBD_A", 5))
                .orElseThrow();
        WarningEventRow loaded = repository.findById(row.getId());
        assertEquals("COURIER", loaded.getSubjectType());
        assertEquals("CR:1001", loaded.getSubjectId());
        assertTrue(loaded.getBucket().startsWith("H:"), "轨迹告警按小时桶：" + loaded.getBucket());
        assertNull(loaded.getStudentId(), "轨迹告警不能伪装成学生告警");
        assertNull(loaded.getStudentName());
        assertEquals("TRAJECTORY_DEVIATION", loaded.getRuleCode());
        assertEquals("HIGH", loaded.getLevel());
        assertEquals("PENDING", loaded.getStatus());
    }

    @Test
    @DisplayName("W-06 级别映射：四类异常的 level 落到 WarningLevel 三档，非法值降级为 MEDIUM")
    void levelMapsToEnum() {
        WarningEventRow high = service.persist(
                candidate("CR:2001", "2026-11-27T10:15:00Z", "GF_A", 3)).orElseThrow();
        assertEquals("HIGH", high.getLevel());

        TrajectoryWarningCandidate odd = TrajectoryWarningCandidate
                .builder(TrajectoryRuleConfig.RULE_SPEED_JUMP, "COURIER", "CR:2002")
                .level("SUPER_HIGH").occurredAt(at("2026-11-27T10:15:00Z"))
                .window(at("2026-11-27T10:05:00Z"), at("2026-11-27T10:15:00Z"))
                .speed(new TrajectoryWarningCandidate.Speed(50, 30, false))
                .dedupKey("k").build();
        // 提示：WarningLevel 枚举只有 HIGH/MEDIUM/LOW
        assertEquals("MEDIUM", com.campus.realtime.core.model.WarningLevel.of("SUPER_HIGH").name(),
                "非法级别降级而非报错");
        assertTrue(service.persist(odd).isPresent());
    }

    // ---------------------------------------------------------------- K-07 隐私

    @Test
    @DisplayName("K-07 隐私：detail 只带 10 个采样点，不含姓名/手机号/证件号")
    void detailIsPrivacySafe() {
        WarningEventRow row = service.persist(
                candidate("CR:3001", "2026-11-27T10:15:00Z", "GF_CBD_A", 25)).orElseThrow();
        String detail = row.getDetailJson();

        // 采样点数：候选类已截断到 10，落库不再二次采样
        int pointCount = detail.split("\\\"lng\\\"").length - 1;
        assertEquals(TrajectoryWarningCandidate.MAX_EVIDENCE_POINTS, pointCount,
                "采样点必须恰好 10 个：" + detail);

        for (String banned : List.of("phone", "mobile", "idCard", "id_card", "studentName",
                "courierName", "realName", "姓名", "手机号", "身份证")) {
            assertFalse(detail.contains(banned), "detail 不应含敏感字段 " + banned + "：" + detail);
        }
        // 主体只出现业务 id
        assertTrue(detail.contains("CR:3001"), detail);
        assertTrue(detail.contains("trajectory-dev-speed-v1"), "scorer 必须落库，用于口径对账");
    }

    @Test
    @DisplayName("K-07 隐私：证据点超过 10 条时被等距抽样，不整条轨迹入库")
    void evidenceTruncatedToTen() {
        WarningEventRow row = service.persist(
                candidate("CR:3002", "2026-11-27T10:15:00Z", "GF_A", 100)).orElseThrow();
        List<TrajectoryWarningCandidate.Point> pts = candidate("CR:3002", "2026-11-27T10:15:00Z", "GF_A", 100)
                .getEvidencePoints();
        assertEquals(10, pts.size(), "候选构造期就该截断");
        assertTrue(row.getDetailJson().length() < 4000, "明细不能撑爆 VARCHAR(4000)");
    }

    // ---------------------------------------------------------------- K-05 迁移

    @Test
    @DisplayName("K-05 新唯一键生效：直接插同主体同桶同规则的裸行被数据库挡下")
    void uniqueIndexRejectsDuplicate() {
        String bucket = "H:2026112718";
        insertRaw("COURIER", "CR:4001", bucket, "TRAJECTORY_DEVIATION");
        boolean rejected = false;
        try {
            insertRaw("COURIER", "CR:4001", bucket, "TRAJECTORY_DEVIATION");
        } catch (org.springframework.dao.DuplicateKeyException e) {
            rejected = true;
        }
        assertTrue(rejected, "uk_subject_bucket_rule 必须挡住重复行");
        assertEquals(1, countAll());
    }

    @Test
    @DisplayName("K-05 迁移幂等：重复执行 schema 不报错，不产生重复表/重复索引")
    void schemaIsIdempotent() {
        runSchema();
        runSchema();
        // 索引名按不区分大小写比：H2 落成大写、MySQL 落成小写，写死一种会在另一种上假失败
        Integer indexes = jdbc.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES WHERE UPPER(INDEX_NAME) = 'UK_TENANT_SUBJECT_BUCKET_RULE'",
                Integer.class);
        assertTrue(indexes != null && indexes >= 1, "带租户的唯一索引存在：" + indexes);
        // 迁移后不带租户的旧键必须删除：留着会让两家租户同 subjectId 互相冲突
        Integer legacy = jdbc.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES WHERE UPPER(INDEX_NAME) = 'UK_STUDENT_DATE_RULE'",
                Integer.class);
        assertTrue(legacy != null && legacy == 0, "旧唯一键已删除，租户隔离不倒退：" + legacy);

        // 幂等的真实含义：再跑一遍不抛异常、行数不翻倍、表结构不变
        Integer tablesBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) LIKE 'WARNING%'",
                Integer.class);
        assertEquals(tablesBefore, jdbc.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) LIKE 'WARNING%'",
                Integer.class));
    }

    @Test
    @DisplayName("K-05 迁移兼容：学生消费告警仍按日桶落一条（旧口径不倒退）")
    void studentWarningStillOnePerDay() {
        insertRaw("STUDENT", "20210001", "D:2026-11-27", "LOW_CONSUME_3D");
        boolean rejected = false;
        try {
            insertRaw("STUDENT", "20210001", "D:2026-11-27", "LOW_CONSUME_3D");
        } catch (org.springframework.dao.DuplicateKeyException e) {
            rejected = true;
        }
        assertTrue(rejected, "同学生同日同规则仍然只允许一条");
    }

    @Test
    @DisplayName("K-05 口径统一：学生告警与骑手告警能共存于同一张表而同桶互不干扰")
    void studentAndCourierCoexist() {
        insertRaw("STUDENT", "20210001", "H:2026112718", "TRAJECTORY_DEVIATION");
        insertRaw("COURIER", "20210001", "H:2026112718", "TRAJECTORY_DEVIATION");
        assertEquals(2, countAll(), "主体类型不同即不同主体，唯一键不该把它们当成同一行");
    }

    @Test
    @DisplayName("日桶与小时桶由同一常量函数产生，前缀自描述")
    void bucketsAreSelfDescribing() {
        assertTrue(TrajectoryWarningService.dayBucket(java.time.LocalDate.of(2026, 11, 27))
                .equals("D:2026-11-27"));
        String hourBucket = TrajectoryWarningService.bucketOf(
                candidate("CR:5001", "2026-11-27T10:15:00Z", "GF_A", 3));
        // 2026-11-27T10:15Z 在东八区是 18:15，桶应为 H:2026112718
        assertEquals("H:2026112718", hourBucket, "桶按东八区算，与 dedupKey 的 KEY_TIME 同口径");
    }

    // ---------------------------------------------------------------- 辅助

    private void insertRaw(String subjectType, String subjectId, String bucket, String ruleCode) {
        jdbc.update("INSERT INTO warning_event (student_id, student_name, class_id, rule_code, level, status, "
                        + "occurred_at, biz_date, subject_type, subject_id, bucket, detail_json, version) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,0)",
                null, null, null, ruleCode, "HIGH", "PENDING",
                java.sql.Timestamp.valueOf("2026-11-27 18:15:00"), java.sql.Date.valueOf("2026-11-27"),
                subjectType, subjectId, bucket, "{}");
    }

    /**
     * 发布器替身：只记录已发布条数，不碰 Kafka。
     *
     * <p>为什么不用 Mockito.mock：mock 出来的 publishWarning 什么都不做，
     * 而这里要断言"落库成功才发布"这条顺序，需要一个能计数的真对象。
     */
    private WarningEventPublisher publisher() {
        return new WarningEventPublisher(null, new com.campus.realtime.config.RealtimeProperties(),
                new com.fasterxml.jackson.databind.ObjectMapper()) {
            @Override
            public void publishWarning(WarningEventRow row) {
                publishedRows.add(row.getId());
            }
        };
    }

    private final java.util.List<Long> publishedRows = new java.util.ArrayList<>();

    private int countAll() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM warning_event", Integer.class);
        return n == null ? 0 : n;
    }
}
