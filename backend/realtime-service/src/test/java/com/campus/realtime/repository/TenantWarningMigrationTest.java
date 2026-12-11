package com.campus.realtime.repository;

import com.campus.realtime.common.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code warning_event} 的 tenant_id 三步迁移用例（第七轮 K-03，A-06）。
 *
 * <p>先建旧结构（无 tenant_id、唯一键不含租户）再跑迁移：线上跑的就是这条路径，
 * 只测新库结构测不到迁移是否真的把旧表改对。
 */
class TenantWarningMigrationTest {

    private JdbcTemplate jdbc;
    private TenantWarningMigration migration;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:wmig_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        ds.setDriverClassName("org.h2.Driver");
        jdbc = new JdbcTemplate(ds);
        // 旧结构：tenant_id 不存在，唯一键是第六轮的不含租户口径
        jdbc.execute("CREATE TABLE warning_event (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "student_id BIGINT NULL, student_name VARCHAR(50), class_id BIGINT, "
                + "rule_code VARCHAR(32) NOT NULL, level VARCHAR(16) NOT NULL, "
                + "status VARCHAR(16) NOT NULL DEFAULT 'PENDING', occurred_at TIMESTAMP NOT NULL, "
                + "biz_date DATE NOT NULL, subject_type VARCHAR(16) NOT NULL DEFAULT 'STUDENT', "
                + "subject_id VARCHAR(64) NOT NULL DEFAULT '', bucket VARCHAR(32) NOT NULL DEFAULT '', "
                + "detail_json VARCHAR(4000), version INT NOT NULL DEFAULT 0, "
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE UNIQUE INDEX uk_subject_bucket_rule ON warning_event "
                + "(subject_type, subject_id, bucket, rule_code)");
        TenantContext.set(TenantContext.DEFAULT);
        migration = new TenantWarningMigration(jdbc);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private void legacyRow(String ruleCode) {
        jdbc.update("INSERT INTO warning_event (rule_code, level, status, occurred_at, biz_date, "
                        + "subject_type, subject_id, bucket, detail_json, version) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,0)",
                ruleCode, "HIGH", "PENDING",
                java.sql.Timestamp.valueOf("2026-11-27 18:15:00"), java.sql.Date.valueOf("2026-11-27"),
                "COURIER", "CR:1001", "H:2026112718", "{}");
    }

    @Test
    @DisplayName("A-06 迁移后历史行全部回填 default，无空值")
    void backfillsLegacyRows() {
        legacyRow("TRAJECTORY_DEVIATION");
        legacyRow("TRAJECTORY_SPEED_JUMP");

        migration.migrate();

        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM warning_event WHERE tenant_id IS NULL", Integer.class));
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM warning_event WHERE tenant_id='default'", Integer.class));
    }

    @Test
    @DisplayName("A-06 迁移幂等：第二次回填 0 行，行数不变")
    void migrationIsIdempotent() {
        legacyRow("TRAJECTORY_DEVIATION");
        Map<String, Object> first = migration.migrate();
        Map<String, Object> second = migration.migrate();

        assertTrue(((Number) first.get("backfilledRows")).intValue() > 0, "第一次应回填存量行");
        assertEquals(0, ((Number) second.get("backfilledRows")).intValue(), "第二次应为 0 行");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM warning_event", Integer.class));
    }

    @Test
    @DisplayName("A-06 唯一键含租户：两租户同 subjectId+bucket+rule 不冲突，各落一条")
    void twoTenantsSameSubjectDoNotConflict() {
        legacyRow("TRAJECTORY_DEVIATION");
        migration.migrate();

        // 同一个 subjectId + bucket + rule，在 t2 下必须能再插一条
        insert("t2", "TRAJECTORY_DEVIATION", "CR:1001", "H:2026112718");
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM warning_event", Integer.class),
                "两租户同主体同桶应各占一行");

        // 但同租户内重复仍要被唯一键挡下
        boolean rejected = false;
        try {
            insert("t2", "TRAJECTORY_DEVIATION", "CR:1001", "H:2026112718");
        } catch (org.springframework.dao.DuplicateKeyException e) {
            rejected = true;
        }
        assertTrue(rejected, "同租户同主体同桶仍只能一条");
    }

    @Test
    @DisplayName("A-06 学生告警唯一键也含租户：两租户同 studentId+日期不冲突")
    void studentUniqueKeyIncludesTenant() {
        migration.migrate();
        insertStudent("default", 20210001L);
        insertStudent("t2", 20210001L);
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM warning_event", Integer.class),
                "两租户同学生同日期应各占一行");

        boolean rejected = false;
        try {
            insertStudent("t2", 20210001L);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            rejected = true;
        }
        assertTrue(rejected, "同租户内同学生同日期仍只能一条");
    }

    @Test
    @DisplayName("A-06 迁移后 tenant_id 为 NOT NULL")
    void columnIsNotNullAfterMigration() {
        legacyRow("TRAJECTORY_DEVIATION");
        migration.migrate();
        assertFalse(columnNullable(), "tenant_id 应收紧为 NOT NULL");
    }

    private void insert(String tenant, String ruleCode, String subjectId, String bucket) {
        jdbc.update("INSERT INTO warning_event (tenant_id, rule_code, level, status, occurred_at, biz_date, "
                        + "subject_type, subject_id, bucket, detail_json, version) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,0)",
                tenant, ruleCode, "HIGH", "PENDING",
                java.sql.Timestamp.valueOf("2026-11-27 18:15:00"), java.sql.Date.valueOf("2026-11-27"),
                "COURIER", subjectId, bucket, "{}");
    }

    private void insertStudent(String tenant, long studentId) {
        jdbc.update("INSERT INTO warning_event (tenant_id, student_id, student_name, rule_code, level, status, "
                        + "occurred_at, biz_date, subject_type, subject_id, bucket, detail_json, version) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,0)",
                tenant, studentId, "学生" + studentId, "LOW_CONSUME_3D", "HIGH", "PENDING",
                java.sql.Timestamp.valueOf("2026-11-27 18:15:00"), java.sql.Date.valueOf("2026-11-27"),
                "STUDENT", String.valueOf(studentId), "D:2026-11-27", "{}");
    }

    private boolean columnNullable() {
        java.util.concurrent.atomic.AtomicBoolean nullable = new java.util.concurrent.atomic.AtomicBoolean(true);
        jdbc.execute((java.sql.Connection con) -> {
            try (java.sql.ResultSet rs = con.getMetaData().getColumns(
                    con.getCatalog(), null, "warning_event", null)) {
                while (rs.next()) {
                    if ("tenant_id".equalsIgnoreCase(rs.getString("COLUMN_NAME"))) {
                        nullable.set(rs.getInt("NULLABLE") != java.sql.DatabaseMetaData.columnNoNulls);
                    }
                }
            }
            return null;
        });
        return nullable.get();
    }
}
