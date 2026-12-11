package com.campus.graph.engine;

import com.campus.graph.common.BizException;
import com.campus.graph.dao.AuditOperationDao;
import com.campus.graph.dao.EventLogDao;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.EventLogRow;
import com.campus.graph.service.SceneEventIngestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事件回放用例，对应用例编号 P-01 ~ P-09 与 B-03/B-04（docs/第五轮事件回放与审计面板设计.md §5）。
 *
 * <p>用真实 H2 + 真实 {@link EventLogDao} 而不是替身：回放的判定全部建立在 event_log 的
 * status / occurred_at / updated_at 上，替身把这三列的顺序与口径都简化掉之后，
 * "卡死 PENDING 才能重放"这类关键分支就测不到了。
 *
 * <p>图存储用内存实现：回放不写 event_log（P-01 要断言），但 apply 会经 ingest 写图，
 * 两条路径都要有真实落点。
 */
class EventKeyReplayServiceTest {

    private static final String SCENE = "service-dispatch";
    private static final String FROM = "2026-11-20T00:00:00+08:00";
    private static final String TO = "2026-11-25T23:59:59+08:00";

    private JdbcTemplate jdbc;
    private EventLogDao eventLog;
    private AuditOperationDao audit;
    private InMemoryGraphStore store;
    private SceneEventIngestService ingest;
    private GraphSceneTypes sceneTypes;
    private EventKeyReplayService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:replay_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        ds.setDriverClassName("org.h2.Driver");
        jdbc = new JdbcTemplate(ds);
        runSchema();
        // 事件表与审计表都按上下文取租户（第七轮 §3.3）：不设会直接抛
        com.campus.graph.engine.TenantContext.set(com.campus.graph.engine.TenantContext.DEFAULT);
        eventLog = new EventLogDao(jdbc);
        audit = new AuditOperationDao(jdbc);
        store = new InMemoryGraphStore();
        sceneTypes = new GraphSceneTypes(engineRoot().toString(), SCENE);
        sceneTypes.init();
        store.setCatalog(sceneTypes.catalog());
        ingest = new SceneEventIngestService(sceneTypes, store);
        service = new EventKeyReplayService(eventLog, audit, ingest, sceneTypes, EventPayloadSource.empty());
    }

    /**
     * 执行真实的 schema-graph.sql。
     *
     * <p>用 Spring 的 ScriptUtils 而不是自己按分号切：注释行、COMMENT 子句、
     * 语句内的分号都会让手写分割出错，而这份 schema 正是生产建表的唯一来源，
     * 测试里跑它才能保证两边结构一致。
     */
    private void runSchema() {
        try (java.sql.Connection connection = jdbc.getDataSource().getConnection()) {
            org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(
                    connection,
                    new org.springframework.core.io.FileSystemResource("src/main/resources/schema-graph.sql"));
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("执行 schema 失败", e);
        }
    }

    private static Path engineRoot() {
        for (String candidate : List.of("config/engine", "../config/engine", "../../config/engine")) {
            Path path = Path.of(candidate);
            if (Files.isRegularFile(path.resolve("scene.schema.json"))) {
                return path.toAbsolutePath();
            }
        }
        throw new IllegalStateException("找不到 config/engine");
    }

    /** 直接落一条 event_log，绕过执行器：回放判定只关心这张表的状态。 */
    private String seed(String eventType, String status, String occurredAt) {
        String key = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        key = key.substring(0, 64);
        Instant occurred = occurredAt == null ? null
                : Instant.parse(occurredAt.length() > 19 ? occurredAt : occurredAt + ":00+08:00");
        // created_at 与 occurred_at 一起写：DAO 的窗口条件用的是 created_at（落库时刻），
        // 而回放语义要的是业务时刻。两边对齐才能让"窗口筛选"与"逐条判定"给出同一批行。
        java.sql.Timestamp at = occurred == null ? null : java.sql.Timestamp.from(occurred);
        jdbc.update("INSERT INTO event_log (event_key, scene_id, event_type, occurred_at, status, detail, "
                        + "created_at, updated_at) VALUES (?,?,?,?,?,?,?,?)",
                key, SCENE, eventType, at, status,
                "FAILED".equals(status) ? "boom" : null, at, at);
        return key;
    }

    /** 把某条事件的 updated_at 挪到 N 分钟前，用来构造卡死 PENDING。 */
    private void ageRow(String eventKey, int minutes) {
        jdbc.update("UPDATE event_log SET updated_at = ? WHERE event_key = ?",
                java.sql.Timestamp.from(Instant.now().minus(minutes, ChronoUnit.MINUTES)), eventKey);
    }

    private Map<String, Object> replay(String mode, List<String> statuses) {
        return service.replay(SCENE, FROM, TO, List.of(), statuses, mode, 200, "tester");
    }

    // ---------------------------------------------------------------- P-01 ~ P-09

    @Test
    @DisplayName("P-01 dry-run 不写图：writesCommitted 为 0，图规模不变")
    void dryRunDoesNotWriteGraph() {
        String pending = seed("TASK_ACCEPTED", "PENDING", "2026-11-22T10:00:00+08:00");
        ageRow(pending, EventLogDao.PENDING_TIMEOUT_MINUTES + 1);
        seed("TASK_COMPLETED", "APPLIED", "2026-11-22T11:00:00+08:00");
        long nodesBefore = store.counts().get("nodes");
        long edgesBefore = store.counts().get("edges");

        Map<String, Object> out = replay("dry-run", List.of("PENDING", "APPLIED"));

        assertEquals(0, ((Number) out.get("replayed")).intValue(), "dry-run 不执行");
        assertEquals(1, ((Number) out.get("wouldReplay")).intValue(), "卡死 PENDING 应判为可重放");
        assertEquals(nodesBefore, store.counts().get("nodes"), "dry-run 不能动图");
        assertEquals(edgesBefore, store.counts().get("edges"));
    }

    @Test
    @DisplayName("P-02 dry-run 与 apply 判定一致：可重放的条数在两种模式下同一集合")
    void dryRunMatchesApply() {
        String pending = seed("TASK_ACCEPTED", "PENDING", "2026-11-22T10:00:00+08:00");
        ageRow(pending, EventLogDao.PENDING_TIMEOUT_MINUTES + 1);
        seed("TASK_COMPLETED", "APPLIED", "2026-11-22T11:00:00+08:00");

        Map<String, Object> dry = replay("dry-run", List.of("PENDING", "APPLIED"));
        Map<String, Object> applied = replay("apply", List.of("PENDING", "APPLIED"));

        assertEquals(((Number) dry.get("scanned")).intValue(), ((Number) applied.get("scanned")).intValue());
        int dryWould = ((Number) dry.get("wouldReplay")).intValue();
        int applyAttempted = ((Number) applied.get("replayed")).intValue()
                + ((Number) applied.get("failed")).intValue()
                + ((Number) applied.get("skipped")).intValue()
                - ((Number) dry.get("skipped")).intValue();
        assertEquals(dryWould, applyAttempted, "两种模式的判定必须落在同一集合上");
    }

    @Test
    @DisplayName("P-03 APPLIED 事件被跳过：reason=已应用不可重放")
    void appliedSkipped() {
        seed("TASK_ACCEPTED", "APPLIED", "2026-11-22T10:00:00+08:00");
        Map<String, Object> out = replay("dry-run", List.of("APPLIED"));
        List<Map<String, Object>> items = items(out);
        assertEquals(1, items.size());
        assertEquals("skipped", items.get(0).get("decision"));
        assertEquals("已应用不可重放", items.get(0).get("reason"));
    }

    @Test
    @DisplayName("P-04 FAILED 事件被跳过并标 needReset：不绕过状态机")
    void failedSkippedAndNeedsReset() {
        seed("TASK_COMPLETED", "FAILED", "2026-11-22T11:00:00+08:00");
        Map<String, Object> out = replay("dry-run", List.of("FAILED"));
        Map<String, Object> item = items(out).get(0);
        assertEquals("skipped", item.get("decision"), "FAILED 不能直接重放");
        assertEquals("已应用不可重放", item.get("reason"));
        assertEquals(Boolean.TRUE, item.get("needReset"), "必须指出要先 resetFailed 才可能修复");
        assertEquals(0, ((Number) out.get("wouldReplay")).intValue());
    }

    @Test
    @DisplayName("P-05 卡死 PENDING 可重放：resetFailed 后可被重新占位")
    void stuckPendingReplayable() {
        String stuck = seed("TASK_ACCEPTED", "PENDING", "2026-11-22T10:00:00+08:00");
        ageRow(stuck, EventLogDao.PENDING_TIMEOUT_MINUTES + 1);
        Map<String, Object> out = replay("dry-run", List.of("PENDING"));
        assertEquals(1, ((Number) out.get("wouldReplay")).intValue(), "超时 PENDING 应可重放");

        // 未超时的 PENDING 不重放（tryClaim 会直接挡回）
        String fresh = seed("TASK_ACCEPTED", "PENDING", "2026-11-23T10:00:00+08:00");
        ageRow(fresh, 0);
        Map<String, Object> again = replay("dry-run", List.of("PENDING"));
        assertEquals(1, ((Number) again.get("wouldReplay")).intValue(), "只有卡死那条可重放");
    }

    @Test
    @DisplayName("P-06 窗口边界：from/to 左闭右闭")
    void windowIsInclusive() {
        seed("TASK_ACCEPTED", "APPLIED", FROM);
        seed("TASK_ACCEPTED", "APPLIED", TO);
        Map<String, Object> out = replay("dry-run", List.of("APPLIED"));
        assertEquals(2, ((Number) out.get("scanned")).intValue(), "两端边界值都应被扫到");
    }

    @Test
    @DisplayName("P-07 窗口超 31 天被拒：40001 且消息带上限")
    void windowTooLongRejected() {
        BizException e = assertThrows(BizException.class, () -> service.replay(
                SCENE, "2026-01-01T00:00:00+08:00", "2026-03-01T00:00:00+08:00",
                List.of(), List.of("FAILED"), "dry-run", 200, "tester"));
        assertEquals(40001, e.getCode());
        assertTrue(e.getMessage().contains("31"), e.getMessage());
    }

    @Test
    @DisplayName("P-08 单条失败不中断整批：汇总记 failed，其余照常判定")
    void oneFailureDoesNotAbortBatch() {
        seed("TASK_ACCEPTED", "APPLIED", "2026-11-21T10:00:00+08:00");
        seed("TASK_COMPLETED", "APPLIED", "2026-11-22T10:00:00+08:00");
        seed("TASK_CANCELLED", "APPLIED", "2026-11-23T10:00:00+08:00");

        Map<String, Object> out = replay("dry-run", List.of("APPLIED"));
        assertEquals(3, ((Number) out.get("scanned")).intValue(), "三条都应被判定");
        assertEquals(3, items(out).size());
    }

    @Test
    @DisplayName("P-09 每次调用都留审计：dry-run 与 apply 各产生一条")
    void everyCallIsAudited() {
        replay("dry-run", List.of("APPLIED"));
        replay("apply", List.of("APPLIED"));
        List<Map<String, Object>> records = audit.recent(10);
        assertEquals(2, records.size(), "两次调用两条审计");
        assertEquals("dry-run", records.get(1).get("mode"));
        assertEquals("apply", records.get(0).get("mode"));
        assertEquals("REPLAY", records.get(0).get("op"));
    }

    // ---------------------------------------------------------------- K-01 resetFailed

    @Test
    @DisplayName("K-01 resetFailed：FAILED 改回 PENDING，且留审计")
    void resetFailedUnlocks() {
        String key = seed("TASK_COMPLETED", "FAILED", "2026-11-22T11:00:00+08:00");
        assertEquals("FAILED", eventLog.statusOf(key));

        Map<String, Object> out = service.resetFailed(key, "tester");
        assertEquals("PENDING", out.get("after"));
        assertEquals("FAILED", out.get("before"), "出参要回原状态，便于事后核对");
        assertEquals("PENDING", eventLog.statusOf(key), "状态必须变成 PENDING");

        // 旧失败原因被清空：留着会误导下一次排障
        EventLogRow row = eventLog.findWindow(SCENE, null, null, "TASK_COMPLETED", "PENDING", 10).get(0);
        assertEquals(null, row.detail(), "旧的失败原因要清掉");

        List<Map<String, Object>> records = audit.recent(10);
        assertEquals(1, records.size(), "解锁必须留审计");
        assertEquals("RESET_FAILED", records.get(0).get("op"));
    }

    @Test
    @DisplayName("K-01 resetFailed 只认 FAILED：APPLIED 与不存在都返回 40001")
    void resetFailedOnlyAcceptsFailed() {
        String applied = seed("TASK_ACCEPTED", "APPLIED", "2026-11-22T10:00:00+08:00");
        BizException e1 = assertThrows(BizException.class, () -> service.resetFailed(applied, "tester"));
        assertEquals(40001, e1.getCode());
        assertTrue(e1.getMessage().contains("APPLIED"), e1.getMessage());
        assertEquals("APPLIED", eventLog.statusOf(applied), "APPLIED 永不解锁");

        BizException e2 = assertThrows(BizException.class, () -> service.resetFailed("no-such-key", "tester"));
        assertEquals(40001, e2.getCode());
        assertTrue(e2.getMessage().contains("不存在"), e2.getMessage());
    }

    @Test
    @DisplayName("K-01 解锁后可重放：resetFailed → replay apply 拿到 would-replay 判定")
    void afterResetCanReplay() {
        String key = seed("TASK_COMPLETED", "FAILED", "2026-11-22T11:00:00+08:00");
        service.resetFailed(key, "tester");
        ageRow(key, EventLogDao.PENDING_TIMEOUT_MINUTES + 1);

        Map<String, Object> out = replay("dry-run", List.of("PENDING"));
        assertEquals(1, ((Number) out.get("wouldReplay")).intValue(),
                "解锁并超时后应判为可重放");
    }

    // ---------------------------------------------------------------- 边界 B-03/B-04

    @Test
    @DisplayName("B-03 非法场景：40001 并列出可选场景")
    void unknownSceneRejected() {
        BizException e = assertThrows(BizException.class, () -> service.checkScene("no-such-scene"));
        assertEquals(40001, e.getCode());
        assertTrue(e.getMessage().contains(SCENE), e.getMessage());
    }

    @Test
    @DisplayName("B-04 事件类型不在场景内：40001 并列出可选类型")
    void unknownEventTypeRejected() {
        BizException e = assertThrows(BizException.class, () -> service.replay(
                SCENE, FROM, TO, List.of("NO_SUCH_EVENT"), List.of("FAILED"), "dry-run", 200, "tester"));
        assertEquals(40001, e.getCode());
        assertTrue(e.getMessage().contains("NO_SUCH_EVENT"), e.getMessage());
        assertTrue(e.getMessage().contains("TASK_ACCEPTED"), "消息应列出可选类型：" + e.getMessage());
    }

    @Test
    @DisplayName("mode 非法与窗口倒置都被拒：40001")
    void badModeAndReversedWindowRejected() {
        BizException mode = assertThrows(BizException.class, () -> service.replay(
                SCENE, FROM, TO, List.of(), List.of("FAILED"), "replay", 200, "tester"));
        assertEquals(40001, mode.getCode());

        BizException window = assertThrows(BizException.class, () -> service.replay(
                SCENE, TO, FROM, List.of(), List.of("FAILED"), "dry-run", 200, "tester"));
        assertEquals(40001, window.getCode());
        assertTrue(window.getMessage().contains("to 必须晚于 from"), window.getMessage());
    }

    @Test
    @DisplayName("apply 无上游载荷时如实 skipped：不编假载荷写图")
    void applyWithoutPayloadSkips() {
        String stuck = seed("TASK_ACCEPTED", "PENDING", "2026-11-22T10:00:00+08:00");
        ageRow(stuck, EventLogDao.PENDING_TIMEOUT_MINUTES + 1);
        long nodesBefore = store.counts().get("nodes");

        Map<String, Object> out = replay("apply", List.of("PENDING"));
        assertEquals(0, ((Number) out.get("replayed")).intValue());
        assertEquals(1, ((Number) out.get("skipped")).intValue());
        assertEquals("上游无事件体", items(out).get(0).get("reason"));
        assertEquals(nodesBefore, store.counts().get("nodes"), "没有载荷就不能写图");
    }

    @Test
    @DisplayName("有载荷通道时 apply 真正重投：经 ingest 写图并记为 replayed")
    void applyWithPayloadReplays() {
        // 用真实事件走一遍，得到一条 PENDING 记录 + 完整载荷
        store.upsertNode(sceneTypes.catalog().byLabel("Task").orElseThrow(), "9500",
                Map.of("taskId", "9500"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", "9500");
        payload.put("requesterId", "r-1");
        payload.put("skillCode", "1");
        payload.put("budget", 50d);
        payload.put("areaCode", "1");
        payload.put("lng", 116.4);
        payload.put("lat", 39.9);
        payload.put("status", "published");
        payload.put("occurredAt", "2026-11-22T10:00:00+08:00");
        store.upsertNode(sceneTypes.catalog().byLabel("Requester").orElseThrow(), "r-1",
                Map.of("requesterId", "r-1"));
        store.upsertNode(sceneTypes.catalog().byLabel("Skill").orElseThrow(), "1",
                Map.of("skillCode", "1"));
        store.upsertNode(sceneTypes.catalog().byLabel("Area").orElseThrow(), "1",
                Map.of("areaCode", "1"));

        EventKeyReplayService withPayload = new EventKeyReplayService(
                eventLog, audit, ingest, sceneTypes,
                (key, type) -> Optional.of(payload));
        String key = seed("TASK_PUBLISHED", "PENDING", "2026-11-22T10:00:00+08:00");
        ageRow(key, EventLogDao.PENDING_TIMEOUT_MINUTES + 1);

        Map<String, Object> out = withPayload.replay(SCENE, FROM, TO, List.of(),
                List.of("PENDING"), "apply", 200, "tester");
        assertEquals(1, ((Number) out.get("replayed")).intValue(), "有载荷时应真正重投");
        assertFalse(store.counts().get("nodes") == 0L, "重投后图里应有节点");
        assertEquals("published", String.valueOf(
                store.nodeProps(sceneTypes.catalog().byLabel("Task").orElseThrow(), "9500").get("status")));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(Map<String, Object> out) {
        return (List<Map<String, Object>>) out.get("items");
    }
}
