package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.dao.EventDupCountDao;
import com.campus.graph.dao.EventLogDao;
import com.campus.graph.dao.GraphResultDao;
import com.campus.graph.domain.EventLogRow;
import com.campus.graph.dto.PageResult;
import com.campus.graph.engine.GraphSceneTypes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审计查询测试，对应用例 A-01 ~ A-10（docs/第五轮事件回放与审计面板设计.md）。
 *
 * <p>用 H2 内存库跑真实 SQL：审计的价值全在"分类计数对不对"和"分页边界对不对"上，
 * 用 Fake 替身把 DAO 换掉等于把这些断言的对象本身删了，测出来的东西没有意义。
 */
class AuditServiceTest {

    private static final String SCENE = "service-dispatch";
    /**
     * 基准时刻取"现在"而不是写死日期：卡死判定是"updated_at 早于 now-5min"，
     * 用固定日期写测试时，过几天跑这条数据就全部落进卡死档，断言会莫名其妙变红。
     */
    private static final Instant NOW = Instant.now();

    private JdbcTemplate jdbc;
    private AuditService service;
    private EventLogDao eventLogDao;
    private GraphResultDao resultDao;
    private EventDupCountDao dupDao;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:audit_" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        jdbc = new JdbcTemplate(ds);
        createSchema();
        // 审计查询强制从上下文取租户（第七轮 §3.3）：不设上下文会直接抛，
        // 这正是"忘了设租户必须当场失败"那条约束在起作用
        com.campus.graph.engine.TenantContext.set(com.campus.graph.engine.TenantContext.DEFAULT);
        eventLogDao = new EventLogDao(jdbc);
        resultDao = new GraphResultDao(jdbc);
        dupDao = new EventDupCountDao(jdbc);
        service = new AuditService(eventLogDao, resultDao, dupDao, new GraphSceneTypes("", "campus"));
    }

    /** 只建本测试用到的三张表：审计查询不碰 algo_result/community_label。 */
    private void createSchema() {
        jdbc.execute("CREATE TABLE event_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "tenant_id VARCHAR(32) NOT NULL DEFAULT 'default', event_key CHAR(64) NOT NULL, "
                + "scene_id VARCHAR(32) NOT NULL, event_type VARCHAR(40) NOT NULL, occurred_at TIMESTAMP NULL, "
                + "status VARCHAR(16) NOT NULL, trace_id VARCHAR(64) NULL, detail VARCHAR(512) NULL, "
                + "created_at TIMESTAMP NOT NULL, updated_at TIMESTAMP NOT NULL, "
                + "CONSTRAINT uk_tenant_event_key UNIQUE (tenant_id, event_key))");
        jdbc.execute("CREATE TABLE graph_sync_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "tenant_id VARCHAR(32) NOT NULL DEFAULT 'default', op VARCHAR(16) NOT NULL, "
                + "node_type VARCHAR(16) NULL, node_id BIGINT NULL, edge_count INT NOT NULL DEFAULT 0, "
                + "source VARCHAR(32) NULL, scene_id VARCHAR(32) NULL, success TINYINT NOT NULL DEFAULT 1, "
                + "error VARCHAR(500) NULL, created_at TIMESTAMP NOT NULL)");
        jdbc.execute("CREATE TABLE event_dup_count (tenant_id VARCHAR(32) NOT NULL DEFAULT 'default', "
                + "scene_id VARCHAR(32) NOT NULL, "
                + "event_type VARCHAR(40) NOT NULL, minute_bucket TIMESTAMP NOT NULL, cnt INT NOT NULL DEFAULT 0, "
                + "PRIMARY KEY (tenant_id, scene_id, event_type, minute_bucket))");
    }

    private void event(String key, String scene, String type, String status, Instant createdAt) {
        jdbc.update("INSERT INTO event_log (event_key, scene_id, event_type, occurred_at, status, trace_id, "
                        + "detail, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?)",
                key, scene, type, Timestamp.from(createdAt), status, null, null,
                Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    private void eventWithDetail(String key, String status, String detail, Instant createdAt) {
        jdbc.update("INSERT INTO event_log (event_key, scene_id, event_type, occurred_at, status, trace_id, "
                        + "detail, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?)",
                key, SCENE, "TASK_ACCEPTED", Timestamp.from(createdAt), status, null, detail,
                Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    private void syncRow(String op, String nodeType, String sceneId, boolean success, Instant createdAt) {
        jdbc.update("INSERT INTO graph_sync_log (op, node_type, node_id, edge_count, source, scene_id, success, "
                        + "error, created_at) VALUES (?,?,?,?,?,?,?,?,?)",
                op, nodeType, 1L, 0, "KAFKA", sceneId, success ? 1 : 0, success ? null : "boom",
                Timestamp.from(createdAt));
    }

    // ---------------------------------------------------------------- A-01 ~ A-04

    @Test
    @DisplayName("A-01 分类计数：APPLIED/FAILED/PENDING/卡死四类各自归位")
    void summaryClassifiesStatuses() {
        event("k1", SCENE, "TASK_ACCEPTED", "APPLIED", NOW);
        event("k2", SCENE, "TASK_ACCEPTED", "APPLIED", NOW);
        event("k3", SCENE, "TASK_COMPLETED", "FAILED", NOW);
        // 处理中：PENDING 且 updated_at 在 5 分钟内
        event("k4", SCENE, "TASK_PUBLISHED", "PENDING", NOW);
        // 卡死：PENDING 且 updated_at 超过 5 分钟
        event("k5", SCENE, "TASK_PUBLISHED", "PENDING", NOW.minusSeconds(3600));

        Map<String, Object> events = eventsOf(service.summary(SCENE, null, null));
        assertEquals(2L, events.get("applied"));
        assertEquals(1L, events.get("failed"));
        assertEquals(1L, events.get("pending"));
        assertEquals(1L, events.get("stuck"), "超时的 PENDING 要算卡死，不能和处理中混成一类");
    }

    @Test
    @DisplayName("A-02 重复投递单独计数，不混进任何事件状态")
    void duplicatesCountedSeparately() {
        event("k1", SCENE, "TASK_ACCEPTED", "APPLIED", NOW);
        jdbc.update("INSERT INTO event_dup_count (scene_id, event_type, minute_bucket, cnt) VALUES (?,?,?,?)",
                SCENE, "TASK_ACCEPTED", Timestamp.from(NOW), 7);

        Map<String, Object> events = eventsOf(service.summary(SCENE, null, null));
        assertEquals(7L, events.get("duplicates"));
        assertEquals(1L, events.get("applied"), "重复投递不能算进 APPLIED");
    }

    @Test
    @DisplayName("A-03 成功率分母不含重复投递：幂等重复不该把成功率压低")
    void successRateExcludesDuplicates() {
        // 4 次成功 + 1 次失败 = 80%；若把 95 次重复投递算进分母会变成 4%
        for (int i = 0; i < 4; i++) {
            syncRow("UPSERT", "Task", SCENE, true, NOW);
        }
        syncRow("UPSERT", "Task", SCENE, false, NOW);
        jdbc.update("INSERT INTO event_dup_count (scene_id, event_type, minute_bucket, cnt) VALUES (?,?,?,?)",
                SCENE, "TASK_ACCEPTED", Timestamp.from(NOW), 95);

        Map<String, Object> summary = service.summary(SCENE, null, null);
        assertEquals(0.8d, ((Number) summary.get("successRate")).doubleValue(), 1e-9,
                "成功率只由成功与失败两组算出，重复投递单独展示");
        Map<String, Object> sync = syncOf(summary);
        assertEquals(4L, sync.get("success"));
        assertEquals(1L, sync.get("failure"));
        assertEquals(95L, eventsOf(summary).get("duplicates"));
    }

    @Test
    @DisplayName("A-04 没有同步尝试时成功率为 null，不是 0%")
    void successRateNullWhenNoAttempts() {
        event("k1", SCENE, "TASK_ACCEPTED", "APPLIED", NOW);
        assertNull(service.summary(SCENE, null, null).get("successRate"),
                "0% 会被读成全失败，实际是这段时间没跑过同步");
    }

    // ---------------------------------------------------------------- A-05 ~ A-07

    @Test
    @DisplayName("A-05 按事件类型过滤 + 按状态过滤，两个条件同时生效")
    void filtersByTypeAndStatus() {
        event("k1", SCENE, "TASK_ACCEPTED", "FAILED", NOW);
        event("k2", SCENE, "TASK_ACCEPTED", "APPLIED", NOW);
        event("k3", SCENE, "TASK_COMPLETED", "FAILED", NOW);

        PageResult<EventLogRow> failedAccept = service.events(SCENE, null, null,
                "TASK_ACCEPTED", "FAILED", 1, 50);
        assertEquals(1, failedAccept.getItems().size());
        assertEquals("k1", failedAccept.getItems().get(0).eventKey());
        assertEquals(1L, failedAccept.getTotal());
    }

    @Test
    @DisplayName("A-06 stuck 可作为筛选值，只返回超时的 PENDING")
    void filtersStuckStatus() {
        event("k1", SCENE, "TASK_ACCEPTED", "PENDING", NOW);
        event("k2", SCENE, "TASK_ACCEPTED", "PENDING", NOW.minusSeconds(3600));

        PageResult<EventLogRow> stuck = service.events(SCENE, null, null, null, "STUCK", 1, 50);
        assertEquals(1, stuck.getItems().size());
        assertEquals("k2", stuck.getItems().get(0).eventKey());
    }

    @Test
    @DisplayName("A-07 按场景过滤：别的场景的行不出现")
    void filtersByScene() {
        event("k1", SCENE, "TASK_ACCEPTED", "APPLIED", NOW);
        event("k2", "campus", "JOIN_CLUB", "APPLIED", NOW);

        PageResult<EventLogRow> page = service.events(SCENE, null, null, null, null, 1, 50);
        assertEquals(1, page.getItems().size());
        assertEquals("k1", page.getItems().get(0).eventKey());
    }

    // ---------------------------------------------------------------- A-08 ~ A-10

    @Test
    @DisplayName("A-08 分页：page/size 生效，total 是过滤后的总数而不是当页条数")
    void pagingReportsFilteredTotal() {
        for (int i = 0; i < 7; i++) {
            event("k" + i, SCENE, "TASK_ACCEPTED", "APPLIED", NOW.plusSeconds(i));
        }
        PageResult<EventLogRow> first = service.events(SCENE, null, null, null, null, 1, 3);
        assertEquals(3, first.getItems().size());
        assertEquals(7L, first.getTotal());
        assertEquals(1, first.getPage());
        assertEquals(3, first.getSize());

        PageResult<EventLogRow> third = service.events(SCENE, null, null, null, null, 3, 3);
        assertEquals(1, third.getItems().size(), "第 3 页只剩 1 条");
        assertEquals(7L, third.getTotal());
    }

    @Test
    @DisplayName("A-09 size 超上限收敛到 200 并标 sizeClamped")
    void sizeClampedAtLimit() {
        PageResult<EventLogRow> page = service.events(SCENE, null, null, null, null, 1, 5000);
        assertEquals(200, page.getSize());
        assertTrue(page.isSizeClamped());

        PageResult<EventLogRow> ok = service.events(SCENE, null, null, null, null, 1, 50);
        assertEquals(50, ok.getSize());
        assertFalse(ok.isSizeClamped(), "未超上限时不能误标");
    }

    @Test
    @DisplayName("A-10 detail 截断到 200 字符，不返回事件体")
    void detailTruncated() {
        String longDetail = "x".repeat(500);
        eventWithDetail("k1", "FAILED", longDetail, NOW);

        EventLogRow row = service.events(SCENE, null, null, null, null, 1, 50).getItems().get(0);
        assertEquals(200, row.detail().length(), "库里 512 的异常栈会把响应撑大，对外只给前 200");
        // EventLogRow 没有事件体字段：表里没有，也不准备有
        assertEquals("k1", row.eventKey());
        assertNotNull(row.status());
    }

    // ---------------------------------------------------------------- 同步与场景

    @Test
    @DisplayName("同步审计：scene_id 精确过滤，不再靠 node_type 推断")
    void syncFilterBySceneIsExact() {
        syncRow("UPSERT", "Task", SCENE, true, NOW);
        syncRow("UPSERT", "Student", "campus", false, NOW);

        PageResult<Map<String, Object>> page = service.sync(SCENE, null, null, null, null, 1, 50);
        assertEquals(1, page.getItems().size());
        assertEquals(SCENE, page.getItems().get(0).get("sceneId"),
                "命中行的 sceneId 就是落库值，不是推断出来的");
        assertEquals(1L, page.getTotal());
    }

    @Test
    @DisplayName("同步审计：op 与 success 过滤各自生效")
    void syncFiltersByOpAndSuccess() {
        syncRow("UPSERT", "Task", SCENE, true, NOW);
        syncRow("DELETE", "Task", SCENE, false, NOW);

        assertEquals(1, service.sync(SCENE, null, null, "DELETE", null, 1, 50).getItems().size());
        assertEquals(1, service.sync(SCENE, null, null, null, true, 1, 50).getItems().size());
        assertEquals(1, service.sync(SCENE, null, null, null, false, 1, 50).getItems().size());
    }

    @Test
    @DisplayName("重复投递明细按事件类型分组")
    void duplicatesGroupedByType() {
        jdbc.update("INSERT INTO event_dup_count (scene_id, event_type, minute_bucket, cnt) VALUES (?,?,?,?)",
                SCENE, "TASK_ACCEPTED", Timestamp.from(NOW), 3);
        jdbc.update("INSERT INTO event_dup_count (scene_id, event_type, minute_bucket, cnt) VALUES (?,?,?,?)",
                SCENE, "TASK_COMPLETED", Timestamp.from(NOW), 5);

        Map<String, Object> out = service.duplicates(SCENE, null, null);
        assertEquals(8L, out.get("total"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) out.get("items");
        assertEquals(2, items.size());
        assertEquals("TASK_COMPLETED", items.get(0).get("eventType"), "按次数降序");
        assertEquals(5L, items.get(0).get("count"));
    }

    @Test
    @DisplayName("时间窗：from 晚于 to 报 40001；格式非法也报 40001")
    void rejectsInvalidWindow() {
        BizException e = assertThrows(BizException.class,
                () -> service.events(SCENE, "2026-11-26T00:00:00+08:00", "2026-11-20T00:00:00+08:00",
                        null, null, 1, 50));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e.getCode());

        BizException bad = assertThrows(BizException.class,
                () -> service.events(SCENE, "2026-11-26 00:00:00", null, null, null, 1, 50));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), bad.getCode());
        assertTrue(bad.getMessage().contains("ISO-8601"), bad.getMessage());
    }

    @Test
    @DisplayName("时间窗生效：窗口外的行不出现")
    void filtersByWindow() {
        event("in", SCENE, "TASK_ACCEPTED", "APPLIED", Instant.parse("2026-11-25T00:00:00Z"));
        event("out", SCENE, "TASK_ACCEPTED", "APPLIED", Instant.parse("2026-11-20T00:00:00Z"));

        PageResult<EventLogRow> page = service.events(SCENE, "2026-11-24T00:00:00+08:00",
                "2026-11-26T00:00:00+08:00", null, null, 1, 50);
        assertEquals(1, page.getItems().size());
        assertEquals("in", page.getItems().get(0).eventKey());
    }

    @Test
    @DisplayName("K-04 迁移：存量行的 scene_id 按标签映射回填，回填后按场景过滤命中它们")
    void backfillFillsSceneIdForLegacyRows() {
        // 模拟存量行：scene_id 为 NULL（加列之前写入的）
        jdbc.update("INSERT INTO graph_sync_log (op, node_type, node_id, edge_count, source, scene_id, success, "
                        + "error, created_at) VALUES (?,?,?,?,?,?,?,?,?)",
                "UPSERT", "Task", 1L, 0, "KAFKA", null, 1, null, Timestamp.from(NOW));
        jdbc.update("INSERT INTO graph_sync_log (op, node_type, node_id, edge_count, source, scene_id, success, "
                        + "error, created_at) VALUES (?,?,?,?,?,?,?,?,?)",
                "UPSERT", "Worker", 1L, 0, "KAFKA", null, 1, null, Timestamp.from(NOW));

        // 回填前：按场景筛不到（scene_id 是 NULL）
        assertEquals(0L, service.sync(SCENE, null, null, null, null, 1, 50).getTotal());

        GraphSceneTypes types = new GraphSceneTypes(engineRoot().toString(), SCENE);
        types.init();
        // 先钉住映射来源：回填按"图标签 -> 场景"取值，映射错了会让整段逻辑静默无效
        assertEquals(SCENE, types.catalog().sceneId(), "场景加载失败会让回填映射为空");
        assertTrue(types.catalog().labels().contains("Task"), "任务标签应在目录里：" + types.catalog().labels());

        GraphSyncSceneBackfill backfill = new GraphSyncSceneBackfill(resultDao, types);
        int updated = backfill.backfill();
        assertEquals(2, updated, "两行存量都应被回填");

        PageResult<Map<String, Object>> page = service.sync(SCENE, null, null, null, null, 1, 50);
        assertEquals(2L, page.getTotal(), "回填后按场景过滤能精确命中");
        assertEquals(SCENE, page.getItems().get(0).get("sceneId"));

        // 幂等：再跑一次不重复更新
        assertEquals(0, backfill.backfill(), "只补 scene_id 为空的行");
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

    @Test
    @DisplayName("重复投递计时：内存累加后 flush 落分钟桶，读得到同一批")
    void dupCounterFlushRoundTrip() {
        dupDao.record(SCENE, "TASK_ACCEPTED");
        dupDao.record(SCENE, "TASK_ACCEPTED");
        dupDao.flush();

        assertEquals(2L, dupDao.count(SCENE, null, null));
        // 再累加一次同一个桶：应当是 UPDATE 累加而不是覆盖
        dupDao.record(SCENE, "TASK_ACCEPTED");
        dupDao.flush();
        assertEquals(3L, dupDao.count(SCENE, null, null));
    }

    @Test
    @DisplayName("鉴权口径：审计四个接口不挂内部令牌（ADMIN 角色即可，见 AuditControllerAuthTest）")
    void auditDoesNotRequireInternalToken() {
        // 控制器方法签名里没有 token 参数即为此口径的编译期证据；
        // 这里再用反射断言一次，防止后续有人"顺手"加上内部令牌校验把面板锁死。
        // 角色校验（ADMIN）在控制器层，用例见 AuditControllerAuthTest。
        for (String name : List.of("summary", "events", "sync", "duplicates")) {
            boolean hasToken = java.util.Arrays.stream(AuditControllerParams.methodsOf(name))
                    .anyMatch(p -> p.getType() == String.class && p.getName().toLowerCase().contains("token"));
            assertFalse(hasToken, name + " 不应有内部令牌参数");
        }
        assertNotNull(service.summary(null, null, null));
    }

    /** 反射辅助：把控制器的方法参数取出来核对。 */
    private static final class AuditControllerParams {
        private static java.lang.reflect.Parameter[] methodsOf(String name) {
            try {
                Class<?> type = Class.forName("com.campus.graph.controller.AuditController");
                for (java.lang.reflect.Method m : type.getDeclaredMethods()) {
                    if (m.getName().equals(name)) {
                        return m.getParameters();
                    }
                }
                return new java.lang.reflect.Parameter[0];
            } catch (ClassNotFoundException e) {
                return new java.lang.reflect.Parameter[0];
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> eventsOf(Map<String, Object> summary) {
        return (Map<String, Object>) summary.get("events");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> syncOf(Map<String, Object> summary) {
        return (Map<String, Object>) summary.get("sync");
    }
}
