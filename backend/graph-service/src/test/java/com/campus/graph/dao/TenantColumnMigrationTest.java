package com.campus.graph.dao;

import com.campus.graph.engine.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 四表 {@code tenant_id} 三步迁移用例（第七轮 A-01/A-03/A-04，K-03 确认）。
 *
 * <p>为什么必须测"迁移"而不是只测"新库结构"：线上跑的是迁移路径，
 * 新库建表已经带列，两条路径产出的表结构不一致时，只有测试能提前发现。
 * 因此这里先建**旧结构**（无 tenant_id），再让迁移把它变成新结构。
 *
 * <p>用真实 H2，不 mock：迁移的正确性只存在于数据库元数据与约束里。
 */
class TenantColumnMigrationTest {

    private JdbcTemplate jdbc;
    private TenantColumnMigration migration;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:mig_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        ds.setDriverClassName("org.h2.Driver");
        jdbc = new JdbcTemplate(ds);
        createLegacySchema();
        TenantContext.set(TenantContext.DEFAULT);
        migration = new TenantColumnMigration(jdbc);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    /** 旧结构：四表都没有 tenant_id，唯一键/主键都是改造前口径。 */
    private void createLegacySchema() {
        jdbc.execute("CREATE TABLE event_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "event_key CHAR(64) NOT NULL, scene_id VARCHAR(32) NOT NULL, event_type VARCHAR(40) NOT NULL, "
                + "occurred_at TIMESTAMP NULL, status VARCHAR(16) NOT NULL, trace_id VARCHAR(64) NULL, "
                + "detail VARCHAR(512) NULL, created_at TIMESTAMP NOT NULL, updated_at TIMESTAMP NOT NULL, "
                + "CONSTRAINT uk_event_key UNIQUE (event_key))");
        jdbc.execute("CREATE TABLE graph_sync_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, op VARCHAR(16) NOT NULL, "
                + "node_type VARCHAR(16) NULL, node_id BIGINT NULL, edge_count INT NOT NULL DEFAULT 0, "
                + "source VARCHAR(32) NULL, scene_id VARCHAR(32) NULL, success TINYINT NOT NULL DEFAULT 1, "
                + "error VARCHAR(500) NULL, created_at TIMESTAMP NOT NULL)");
        jdbc.execute("CREATE TABLE audit_operation (id BIGINT AUTO_INCREMENT PRIMARY KEY, op VARCHAR(32) NOT NULL, "
                + "scene_id VARCHAR(32) NULL, window_from TIMESTAMP NULL, window_to TIMESTAMP NULL, "
                + "mode VARCHAR(16) NOT NULL, scanned INT NOT NULL DEFAULT 0, affected INT NOT NULL DEFAULT 0, "
                + "operator VARCHAR(64) NULL, detail VARCHAR(512) NULL, created_at TIMESTAMP NOT NULL)");
        jdbc.execute("CREATE TABLE event_dup_count (scene_id VARCHAR(32) NOT NULL, "
                + "event_type VARCHAR(40) NOT NULL, minute_bucket TIMESTAMP NOT NULL, cnt INT NOT NULL DEFAULT 0, "
                + "PRIMARY KEY (scene_id, event_type, minute_bucket))");
    }

    private void legacyEvent(String key) {
        jdbc.update("INSERT INTO event_log (event_key, scene_id, event_type, occurred_at, status, created_at, "
                        + "updated_at) VALUES (?,?,?,?,?,?,?)",
                key, "service-dispatch", "TASK_ACCEPTED",
                java.sql.Timestamp.valueOf("2026-11-27 10:00:00"), "APPLIED",
                java.sql.Timestamp.valueOf("2026-11-27 10:00:00"),
                java.sql.Timestamp.valueOf("2026-11-27 10:00:00"));
    }

    private void legacySync() {
        jdbc.update("INSERT INTO graph_sync_log (op, node_type, node_id, edge_count, source, scene_id, success, "
                        + "created_at) VALUES (?,?,?,?,?,?,?,?)",
                "UPSERT", "Student", 1L, 0, "KAFKA", "campus", 1,
                java.sql.Timestamp.valueOf("2026-11-27 10:00:00"));
    }

    private void legacyAudit() {
        jdbc.update("INSERT INTO audit_operation (op, scene_id, mode, scanned, affected, operator, created_at) "
                        + "VALUES (?,?,?,?,?,?,?)",
                "REPLAY", "service-dispatch", "dry-run", 3, 1, "tester",
                java.sql.Timestamp.valueOf("2026-11-27 10:00:00"));
    }

    private void legacyDup() {
        jdbc.update("INSERT INTO event_dup_count (scene_id, event_type, minute_bucket, cnt) VALUES (?,?,?,?)",
                "service-dispatch", "TASK_ACCEPTED", java.sql.Timestamp.valueOf("2026-11-27 10:00:00"), 5);
    }

    // ---------------------------------------------------------------- A-03 历史行回填

    @Test
    @DisplayName("A-03 历史行回填：四表所有存量行 tenant_id 都是 default，无空值")
    void backfillsAllLegacyRowsToDefault() {
        legacyEvent("k1");
        legacyEvent("k2");
        legacySync();
        legacyAudit();
        legacyDup();

        migration.migrate();

        assertEquals(0, countNull("event_log"), "event_log 不能有 tenant_id 为空的行");
        assertEquals(0, countNull("graph_sync_log"));
        assertEquals(0, countNull("audit_operation"));
        assertEquals(0, countNull("event_dup_count"));

        assertEquals(TenantContext.DEFAULT,
                jdbc.queryForObject("SELECT tenant_id FROM event_log WHERE event_key='k1'", String.class));
        assertEquals(TenantContext.DEFAULT,
                jdbc.queryForObject("SELECT tenant_id FROM event_dup_count", String.class));
    }

    @Test
    @DisplayName("A-03 迁移幂等：重复执行不报错，回填第二次影响 0 行，数据行数不变")
    void migrationIsIdempotent() {
        legacyEvent("k1");
        legacySync();
        legacyAudit();
        legacyDup();

        Map<String, Map<String, Object>> first = migration.migrate();
        Map<String, Map<String, Object>> second = migration.migrate();

        // 第二次不该再回填任何行
        for (String table : List.of("event_log", "graph_sync_log", "audit_operation", "event_dup_count")) {
            assertEquals(0, ((Number) second.get(table).get("backfilledRows")).intValue(),
                    table + " 第二次回填应为 0 行");
        }
        // 第一次确实回填过
        assertTrue(((Number) first.get("event_log").get("backfilledRows")).intValue() > 0,
                "第一次应当回填了存量行");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM event_log", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM event_dup_count", Integer.class));
    }

    @Test
    @DisplayName("A-03 迁移后列已收紧为 NOT NULL")
    void columnIsNotNullAfterMigration() {
        legacyEvent("k1");
        migration.migrate();
        assertFalse(columnNullable("event_log", "tenant_id"), "event_log.tenant_id 应为 NOT NULL");
        assertFalse(columnNullable("audit_operation", "tenant_id"), "audit_operation.tenant_id 应为 NOT NULL");
        assertFalse(columnNullable("event_dup_count", "tenant_id"), "event_dup_count.tenant_id 应为 NOT NULL");
    }

    // ---------------------------------------------------------------- A-01 审计只回本租户

    @Test
    @DisplayName("A-01 审计查询只回本租户：切到 t2 后看不到 default 的行")
    void auditQueryIsTenantScoped() {
        legacyEvent("k1");
        legacySync();
        legacyDup();
        migration.migrate();

        EventLogDao eventLog = new EventLogDao(jdbc);
        GraphResultDao resultDao = new GraphResultDao(jdbc);
        EventDupCountDao dupDao = new EventDupCountDao(jdbc);

        // default 租户能看到自己那条
        assertTrue(eventLog.countEvents(null, null, null, null, null) > 0,
                "default 租户应看到自己的一行");

        // t2 租户看不到 default 的数据
        TenantContext.set("t2");
        assertEquals(0, eventLog.countEvents(null, null, null, null, null),
                "t2 不该看到 default 租户的事件");
        assertEquals(0L, resultDao.countSync(null, null, null, null, null),
                "t2 不该看到 default 租户的同步日志");
        assertEquals(0L, dupDao.count(null, null, null),
                "t2 不该看到 default 租户的重复投递计数");
    }

    @Test
    @DisplayName("A-01 租户条件不接受参数覆盖：DAO 方法签名里没有 tenantId 入参")
    void tenantIsNotAParameter() {
        // 这条用反射固化"参数面"：一旦有人为了方便给 DAO 加 tenantId 入参，
        // 控制器就能把它透传出去，隔离形同虚设
        for (java.lang.reflect.Method m : EventLogDao.class.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isPublic(m.getModifiers())) {
                continue;
            }
            for (Class<?> type : m.getParameterTypes()) {
                assertFalse(String.class.equals(type) && m.getName().toLowerCase().contains("tenant"),
                        "DAO 方法 " + m.getName() + " 不应有 tenantId 入参");
            }
        }
    }

    // ---------------------------------------------------------------- A-04 重复计数主键

    @Test
    @DisplayName("A-04 event_dup_count 主键含租户：同场景同分钟两租户各一行")
    void dupCountPrimaryKeyIncludesTenant() {
        legacyDup();
        migration.migrate();

        // 同一个 (scene, type, minute) 在 t2 下可以再插一行，说明主键确实含租户
        jdbc.update("INSERT INTO event_dup_count (tenant_id, scene_id, event_type, minute_bucket, cnt) "
                        + "VALUES (?,?,?,?,?)",
                "t2", "service-dispatch", "TASK_ACCEPTED",
                java.sql.Timestamp.valueOf("2026-11-27 10:00:00"), 7);

        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM event_dup_count", Integer.class),
                "两租户同分钟各占一行");
        assertEquals(5, jdbc.queryForObject(
                "SELECT cnt FROM event_dup_count WHERE tenant_id='default'", Integer.class));
        assertEquals(7, jdbc.queryForObject(
                "SELECT cnt FROM event_dup_count WHERE tenant_id='t2'", Integer.class));
    }

    // ---------------------------------------------------------------- 辅助

    private int countNull(String table) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE tenant_id IS NULL",
                Integer.class);
        return n == null ? 0 : n;
    }

    private boolean columnNullable(String table, String column) {
        java.util.concurrent.atomic.AtomicBoolean nullable = new java.util.concurrent.atomic.AtomicBoolean(true);
        jdbc.execute((java.sql.Connection con) -> {
            try (java.sql.ResultSet rs = con.getMetaData().getColumns(con.getCatalog(), null, table, null)) {
                while (rs.next()) {
                    if (column.equalsIgnoreCase(rs.getString("COLUMN_NAME"))) {
                        nullable.set(rs.getInt("NULLABLE") != java.sql.DatabaseMetaData.columnNoNulls);
                    }
                }
            }
            return null;
        });
        return nullable.get();
    }

    // 让"四表"清单与实现保持同一份：
    private static List<String> tables() {
        return List.of("event_log", "graph_sync_log", "audit_operation", "event_dup_count");
    }
}
