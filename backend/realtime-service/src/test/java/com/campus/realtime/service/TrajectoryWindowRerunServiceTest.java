package com.campus.realtime.service;

import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.common.TenantContext;
import com.campus.realtime.core.rule.TrajectorySample;
import com.campus.realtime.core.rule.TrajectoryWarningCandidate;
import com.campus.realtime.domain.WarningEventRow;
import com.campus.realtime.repository.WarningRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 轨迹告警按时间窗重跑的编排用例（契约 §5.9.1，t26 缺口补齐）。
 *
 * <p>用真实 H2 + 真实 {@code schema-realtime.sql}，不 mock 仓储：幂等的正确性一半在
 * 判定（去重键复用），一半在数据库唯一键。用 Map 替身测等于只测了前一半，
 * 而"重跑把同一条异常写成两条"恰恰是后一半失效才会发生的事。
 *
 * <p>判定逻辑本身不在这里重测：{@code TrajectoryWindowRerunTest}（16 项）已经锁住
 * 窗口裁剪、三态与键格式。这里验的是编排——租户切换、模式分叉、参数拒绝、幂等。
 */
class TrajectoryWindowRerunServiceTest {

    private static final Instant FROM = Instant.parse("2026-11-26T02:00:00Z");
    private static final Instant TO = Instant.parse("2026-11-26T03:00:00Z");

    private JdbcTemplate jdbc;
    private WarningRepository repository;
    private TrajectoryWindowRerunService service;
    private final Map<String, List<TrajectorySample>> tracks = new LinkedHashMap<>();
    private final List<Long> published = new ArrayList<>();

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:rerun_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        ds.setDriverClassName("org.h2.Driver");
        jdbc = new JdbcTemplate(ds);
        runSchema();
        repository = new WarningRepository(jdbc);
        TrajectoryWarningService warningService = new TrajectoryWarningService(repository, null,
                publisher(), new ObjectMapper());
        service = new TrajectoryWindowRerunService(new MapSampleSource(tracks),
                new com.campus.realtime.repository.TrajectoryRerunDao(jdbc),
                warningService, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private void runSchema() {
        try (java.sql.Connection c = jdbc.getDataSource().getConnection()) {
            org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(
                    c, new org.springframework.core.io.FileSystemResource(
                            "src/main/resources/schema-realtime.sql"));
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("执行 schema 失败", e);
        }
    }

    /** 发布器替身：只计数，不碰 Kafka（与 TrajectoryWarningServiceTest 同一写法）。 */
    private WarningEventPublisher publisher() {
        return new WarningEventPublisher(null, new com.campus.realtime.config.RealtimeProperties(),
                new ObjectMapper()) {
            @Override
            public void publishWarning(WarningEventRow row) {
                published.add(row.getId());
            }
        };
    }

    private static double northMeters(double baseLat, double meters) {
        return baseLat + meters / 111320d;
    }

    /** 偏离轨迹：最后一点出围栏 736m（&gt;500m 阈值），隐含速度远低于 30mps。 */
    private static List<TrajectorySample> deviationTrack() {
        return List.of(
                new TrajectorySample(Instant.parse("2026-11-26T02:00:00Z"), 116.4012, 39.9099),
                new TrajectorySample(Instant.parse("2026-11-26T02:02:00Z"), 116.4012, northMeters(39.9099, 412)),
                new TrajectorySample(Instant.parse("2026-11-26T02:04:00Z"), 116.4012, northMeters(39.9099, 824)),
                new TrajectorySample(Instant.parse("2026-11-26T02:06:00Z"), 116.4012, northMeters(39.9099, 1236)));
    }

    private static List<TrajectorySample> normalTrack() {
        return List.of(
                new TrajectorySample(Instant.parse("2026-11-26T02:00:00Z"), 116.4012, 39.9099, 5d),
                new TrajectorySample(Instant.parse("2026-11-26T02:00:20Z"), 116.4016, 39.9102, 5d),
                new TrajectorySample(Instant.parse("2026-11-26T02:00:40Z"), 116.4020, 39.9105, 5d));
    }

    private static TrajectoryWarningCandidate.Geofence fence() {
        return new TrajectoryWarningCandidate.Geofence("GF_CBD_A", 116.4012, 39.9099, 500d);
    }

    private TrajectoryWindowRerunService.Request request(String mode, String tenantId) {
        return new TrajectoryWindowRerunService.Request(FROM, TO, List.of("CO5001"), List.of(),
                List.of(fence()), mode, tenantId);
    }

    private int countAll() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM warning_event", Integer.class);
        return n == null ? 0 : n;
    }

    // ---------------------------------------------------------------- 正常路径

    @Test
    @DisplayName("R-01 dry-run：算出 wouldCreate 但不落库，created 恒 0")
    void dryRunComputesButDoesNotPersist() {
        tracks.put("CO5001", deviationTrack());

        Map<String, Object> data = service.rerun(request("dry-run", "default"));

        assertEquals("dry-run", data.get("mode"));
        assertEquals(1, data.get("scanned"));
        assertEquals(1, data.get("wouldCreate"), "窗口内应重算出 1 条新异常");
        assertEquals(0, data.get("created"), "预演不写库，created 必须是 0 而不是等于 wouldCreate");
        assertEquals(0, countAll(), "预演不得写 warning_event");
        assertTrue(published.isEmpty(), "预演不得发事件");
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) data.get("counts");
        assertEquals(1, counts.get("NEW"));
    }

    @Test
    @DisplayName("apply：算出新异常并落库，字段与在线告警同一套（COURIER + 小时桶）")
    void applyPersistsWithOnlineShape() {
        tracks.put("CO5001", deviationTrack());

        Map<String, Object> data = service.rerun(request("apply", "default"));

        assertEquals(1, data.get("created"));
        assertEquals(1, countAll(), "apply 应落一条");
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM warning_event");
        assertEquals("COURIER", row.get("subject_type"));
        assertEquals("CO5001", row.get("subject_id"));
        assertEquals("TRAJECTORY_DEVIATION", row.get("rule_code"));
        assertTrue(String.valueOf(row.get("bucket")).startsWith("H:"), "轨迹告警按小时桶");
        assertEquals(1, published.size(), "落库成功才发事件");
    }

    @Test
    @DisplayName("无异常窗口：NEW/DUPLICATE 都为 0，NOT_ANOMALY 计 1，不写库")
    void quietWindowProducesNothing() {
        tracks.put("CO5001", normalTrack());

        Map<String, Object> data = service.rerun(request("apply", "default"));

        assertEquals(0, data.get("wouldCreate"));
        assertEquals(0, countAll());
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) data.get("counts");
        assertEquals(1, counts.get("NOT_ANOMALY"));
    }

    @Test
    @DisplayName("窗口裁剪生效：异常在隔壁窗口时本窗判 NOT_ANOMALY")
    void windowIsRespected() {
        tracks.put("CO5001", deviationTrack());

        Map<String, Object> data = service.rerun(new TrajectoryWindowRerunService.Request(
                Instant.parse("2026-11-26T02:10:00Z"), Instant.parse("2026-11-26T02:20:00Z"),
                List.of("CO5001"), List.of(), List.of(fence()), "apply", "default"));

        assertEquals(0, data.get("wouldCreate"), "相邻窗口不得继承上一个窗口的异常");
        assertEquals(0, countAll());
    }

    @Test
    @DisplayName("内联轨迹点：不经采样来源也能重算，apply 落库并标 sampleSource=inline")
    void inlineSamplesWork() {
        Map<String, List<TrajectorySample>> inline = Map.of("CO5001", deviationTrack());
        TrajectoryWindowRerunService.Request req = new TrajectoryWindowRerunService.Request(
                FROM, TO, List.of(), List.of(), List.of(fence()), "apply", "default", inline);

        Map<String, Object> data = service.rerun(req);

        assertEquals("inline", data.get("sampleSource"));
        assertEquals(1, data.get("scanned"));
        assertEquals(1, data.get("created"));
        assertEquals(1, countAll());
    }

    @Test
    @DisplayName("内联点优先于采样来源：显式给了数据就不被服务端默认空来源覆盖")
    void inlineOverridesSource() {
        tracks.put("CO5001", normalTrack());
        Map<String, List<TrajectorySample>> inline = Map.of("CO5001", deviationTrack());

        Map<String, Object> data = service.rerun(new TrajectoryWindowRerunService.Request(
                FROM, TO, List.of("CO5001"), List.of(), List.of(fence()), "dry-run", "default", inline));

        assertEquals(1, data.get("wouldCreate"), "应按内联的偏离轨迹算出异常，而不是来源里的正常轨迹");
    }

    @Test
    @DisplayName("只带点不带 subjectIds：主体清单从点里推出来，不让调用方写两遍")
    void subjectsDerivedFromInlineSamples() {
        Map<String, List<TrajectorySample>> inline = new LinkedHashMap<>();
        inline.put("CO5001", deviationTrack());
        inline.put("CO5002", normalTrack());

        Map<String, Object> data = service.rerun(new TrajectoryWindowRerunService.Request(
                FROM, TO, List.of(), List.of(), List.of(fence()), "dry-run", "default", inline));

        assertEquals(2, data.get("scanned"));
        assertEquals(1, data.get("wouldCreate"));
    }

    // ---------------------------------------------------------------- 幂等

    @Test
    @DisplayName("R-02 幂等：同一窗口 apply 两次，库里仍只有一条，第二次判 DUPLICATE")
    void applyTwiceIsIdempotent() {
        tracks.put("CO5001", deviationTrack());

        Map<String, Object> first = service.rerun(request("apply", "default"));
        Map<String, Object> second = service.rerun(request("apply", "default"));

        assertEquals(1, first.get("created"));
        assertEquals(0, second.get("created"), "第二次不应再写库");
        assertEquals(0, second.get("wouldCreate"), "已发键命中后应判 DUPLICATE 而不是 NEW");
        assertEquals(1, countAll(), "库里只能有一条");
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) second.get("counts");
        assertEquals(1, counts.get("DUPLICATE"));
    }

    @Test
    @DisplayName("R-02 dry-run 连跑两次结果一致：去重键来自库内已发告警，不靠内存状态")
    void dryRunIsRepeatable() {
        tracks.put("CO5001", deviationTrack());
        service.rerun(request("apply", "default"));

        Map<String, Object> a = service.rerun(request("dry-run", "default"));
        Map<String, Object> b = service.rerun(request("dry-run", "default"));

        assertEquals(0, a.get("wouldCreate"), "已落库的那条应判 DUPLICATE");
        assertEquals(a.get("counts").toString(), b.get("counts").toString(), "同一输入两次结果必须逐字一致");
    }

    // ---------------------------------------------------------------- 非法参数

    @Test
    @DisplayName("R-04 非法窗口：from ≥ to、缺值、超过 31 天都回 10001")
    void invalidWindowRejected() {
        tracks.put("CO5001", deviationTrack());

        assertCode(ErrorCode.PARAM_INVALID, () -> service.rerun(new TrajectoryWindowRerunService.Request(
                TO, FROM, List.of("CO5001"), List.of(), List.of(), "dry-run", "default")));
        assertCode(ErrorCode.PARAM_INVALID, () -> service.rerun(new TrajectoryWindowRerunService.Request(
                null, TO, List.of("CO5001"), List.of(), List.of(), "dry-run", "default")));
        assertCode(ErrorCode.PARAM_INVALID, () -> service.rerun(new TrajectoryWindowRerunService.Request(
                FROM, FROM.plusSeconds(32L * 24 * 3600), List.of("CO5001"), List.of(), List.of(),
                "dry-run", "default")));
    }

    @Test
    @DisplayName("R-04 非法 mode：拼错就拒绝，绝不默认成 apply")
    void invalidModeRejected() {
        tracks.put("CO5001", deviationTrack());
        assertCode(ErrorCode.PARAM_INVALID, () -> service.rerun(request("aply", "default")));
        assertEquals(0, countAll(), "mode 非法时不得写库");
    }

    @Test
    @DisplayName("非法租户：字符集不符回 10001，不静默落到 default")
    void invalidTenantRejected() {
        tracks.put("CO5001", deviationTrack());
        assertCode(ErrorCode.PARAM_INVALID, () -> service.rerun(request("dry-run", "Default Tenant")));
    }

    @Test
    @DisplayName("多边形围栏：明确拒绝而不是静默忽略（否则表现为「传了没生效」）")
    void polygonFenceRejected() {
        tracks.put("CO5001", deviationTrack());
        TrajectoryWarningCandidate.Geofence polygon = TrajectoryWarningCandidate.Geofence.polygon(
                "GF_POLY", List.of(new TrajectoryWarningCandidate.Geofence.Vertex(116.40, 39.90),
                        new TrajectoryWarningCandidate.Geofence.Vertex(116.41, 39.90),
                        new TrajectoryWarningCandidate.Geofence.Vertex(116.41, 39.91)));
        assertCode(ErrorCode.PARAM_INVALID, () -> service.rerun(new TrajectoryWindowRerunService.Request(
                FROM, TO, List.of("CO5001"), List.of(), List.of(polygon), "dry-run", "default")));
    }

    @Test
    @DisplayName("规则过滤：命中但不在本次范围时计 skipped 且不落库")
    void ruleFilterSkipsOutOfScope() {
        tracks.put("CO5001", deviationTrack());

        Map<String, Object> data = service.rerun(new TrajectoryWindowRerunService.Request(
                FROM, TO, List.of("CO5001"), List.of("TRAJECTORY_SPEED_JUMP"), List.of(fence()),
                "apply", "default"));

        assertEquals(0, data.get("created"));
        assertEquals(1, data.get("skipped"));
        assertEquals(0, countAll());
    }

    // ---------------------------------------------------------------- 租户隔离

    @Test
    @DisplayName("R-05 租户隔离：t2 重跑看不到 default 已落库的告警，各自独立落一条")
    void tenantIsolation() {
        tracks.put("CO5001", deviationTrack());

        service.rerun(request("apply", "default"));
        assertEquals(1, countAll());

        // t2 租户下重跑：default 的那条对它不可见，因此仍判 NEW 并落自己的那条
        Map<String, Object> other = service.rerun(request("apply", "t2"));
        assertEquals(1, other.get("wouldCreate"), "跨租户不得读到别的租户已发告警");
        assertEquals("t2", other.get("tenantId"));

        Integer t2Rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM warning_event WHERE tenant_id='t2'", Integer.class);
        Integer defaultRows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM warning_event WHERE tenant_id='default'", Integer.class);
        assertEquals(1, t2Rows, "t2 自己一条");
        assertEquals(1, defaultRows, "default 不受影响");
    }

    @Test
    @DisplayName("R-05 重跑结束后租户上下文被复原，不泄漏到后续调用")
    void tenantContextRestored() {
        tracks.put("CO5001", deviationTrack());
        TenantContext.set("default");

        service.rerun(request("dry-run", "t2"));

        assertEquals("default", TenantContext.get(), "callAs 必须恢复进入前的租户");
    }

    // ---------------------------------------------------------------- 空来源

    @Test
    @DisplayName("没有接采样点来源时如实返回 scanned=0，不编造告警")
    void emptySourceProducesNothing() {
        TrajectoryWindowRerunService empty = new TrajectoryWindowRerunService(TrajectorySampleSource.empty(),
                new com.campus.realtime.repository.TrajectoryRerunDao(jdbc),
                new TrajectoryWarningService(repository, null, publisher(), new ObjectMapper()),
                new ObjectMapper());

        Map<String, Object> data = empty.rerun(new TrajectoryWindowRerunService.Request(
                FROM, TO, List.of(), List.of(), List.of(), "apply", "default"));

        assertEquals(0, data.get("scanned"));
        assertEquals(0, data.get("created"));
        assertEquals(0, countAll());
        assertEquals("none", data.get("sampleSource"));
        assertFalse(String.valueOf(data.get("items")).contains("NEW"), "没有数据就不该有 NEW");
    }

    private static void assertCode(ErrorCode expected, Runnable call) {
        BizException e = assertThrows(BizException.class, call::run);
        assertEquals(expected.getCode(), e.getErrorCode().getCode());
    }

    /** 采样点来源替身：按 subjectId 直接给点，避免为了造轨迹去起位置源。 */
    private record MapSampleSource(Map<String, List<TrajectorySample>> tracks) implements TrajectorySampleSource {

        @Override
        public String kind() {
            return "memory";
        }

        @Override
        public List<String> subjectIds(Instant from, Instant to) {
            return List.copyOf(tracks.keySet());
        }

        @Override
        public List<TrajectorySample> load(String subjectId, Instant from, Instant to) {
            return tracks.getOrDefault(subjectId, List.of());
        }
    }
}
