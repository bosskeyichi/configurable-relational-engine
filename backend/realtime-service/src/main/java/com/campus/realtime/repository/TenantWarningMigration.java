package com.campus.realtime.repository;

import com.campus.realtime.common.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code warning_event} 加 {@code tenant_id} 的三步迁移（第七轮 K-03 确认，与 graph-service 同口径）。
 *
 * <h3>三步而不是一步</h3>
 * 一步 {@code ADD COLUMN ... NOT NULL DEFAULT} 在 MySQL 上会按行重写并可能长时间持锁。
 * 拆分后每步都能单独重跑：
 * <ol>
 *   <li>加可空列（只改元数据）；</li>
 *   <li>回填 {@code default}（只更新空值，幂等）；</li>
 *   <li>收紧 NOT NULL（此时无行违反约束）。</li>
 * </ol>
 *
 * <h3>回填值为什么是 default</h3>
 * 迁移是历史数据的一次性归一，跑迁移时没有"当前请求"。设计 §1.1 已定 default 是唯一的
 * 无前缀租户，且 {@code tenants/} 目录此前不存在，历史上不可能有非 default 数据（K-07）。
 *
 * <h3>唯一键也要带租户</h3>
 * 只加列不换唯一键的话，租户 A 与 B 的同一个 subjectId+bucket 仍会互相顶掉——加了列却
 * 没有隔离效果，这是最容易漏的一半。新键先建、旧键后删，中途失败不会留下无唯一键的窗口。
 */
@Component
public class TenantWarningMigration {

    private static final Logger log = LoggerFactory.getLogger(TenantWarningMigration.class);

    private static final String TABLE = "warning_event";

    private final JdbcTemplate jdbc;

    public TenantWarningMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 跑完整三步 + 唯一键替换。可重复调用。 */
    public Map<String, Object> migrate() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tenantId", TenantContext.DEFAULT);

        if (!columnExists("tenant_id")) {
            jdbc.execute("ALTER TABLE " + TABLE + " ADD COLUMN tenant_id VARCHAR(32) NULL");
            result.put("addedColumn", true);
        } else {
            result.put("addedColumn", false);
        }

        // 只更新空值：重复执行第二次影响 0 行
        int backfilled = jdbc.update("UPDATE " + TABLE
                + " SET tenant_id = ? WHERE tenant_id IS NULL", TenantContext.DEFAULT);
        result.put("backfilledRows", backfilled);

        // 新唯一键先建：带上租户，两家同 subjectId 才不互相顶掉
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS uk_tenant_subject_bucket_rule "
                + "ON " + TABLE + " (tenant_id, subject_type, subject_id, bucket, rule_code)");
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS uk_tenant_student_date_rule "
                + "ON " + TABLE + " (tenant_id, student_id, biz_date, rule_code)");
        // 旧键后删：不带租户的旧键留着会让两家互相冲突
        for (String legacy : new String[]{"uk_subject_bucket_rule", "uk_student_date_rule"}) {
            try {
                jdbc.execute("DROP INDEX IF EXISTS " + legacy + " ON " + TABLE);
            } catch (Exception e) {
                // H2 的 DROP INDEX 不带 ON，另一种写法再试一次
                try {
                    jdbc.execute("DROP INDEX IF EXISTS " + legacy);
                } catch (Exception ignored) {
                    log.debug("旧唯一键 {} 不存在或已删除：{}", legacy, e.getMessage());
                }
            }
        }
        result.put("uniqueKeysRebuilt", true);

        if (!isNotNull("tenant_id")) {
            try {
                jdbc.execute("ALTER TABLE " + TABLE + " ALTER COLUMN tenant_id SET NOT NULL");
            } catch (Exception e) {
                jdbc.execute("ALTER TABLE " + TABLE
                        + " MODIFY COLUMN tenant_id VARCHAR(32) NOT NULL DEFAULT 'default'");
            }
            result.put("tightened", true);
        } else {
            result.put("tightened", false);
        }
        log.info("warning_event tenant_id 三步迁移完成：{}", result);
        return result;
    }

    private boolean columnExists(String column) {
        java.util.concurrent.atomic.AtomicBoolean found = new java.util.concurrent.atomic.AtomicBoolean(false);
        try {
            jdbc.execute((java.sql.Connection con) -> {
                for (String name : new String[]{TABLE, TABLE.toUpperCase(java.util.Locale.ROOT)}) {
                    try (java.sql.ResultSet rs = con.getMetaData().getColumns(con.getCatalog(), null, name, null)) {
                        while (rs.next()) {
                            if (column.equalsIgnoreCase(rs.getString("COLUMN_NAME"))) {
                                found.set(true);
                            }
                        }
                    }
                }
                return null;
            });
        } catch (Exception e) {
            log.warn("读取 {} 列清单失败：{}", TABLE, e.getMessage());
        }
        return found.get();
    }

    private boolean isNotNull(String column) {
        java.util.concurrent.atomic.AtomicBoolean notNull = new java.util.concurrent.atomic.AtomicBoolean(false);
        try {
            jdbc.execute((java.sql.Connection con) -> {
                try (java.sql.ResultSet rs = con.getMetaData().getColumns(con.getCatalog(), null, TABLE, null)) {
                    while (rs.next()) {
                        if (column.equalsIgnoreCase(rs.getString("COLUMN_NAME"))) {
                            notNull.set(rs.getInt("NULLABLE") == java.sql.DatabaseMetaData.columnNoNulls);
                        }
                    }
                }
                return null;
            });
        } catch (Exception e) {
            log.warn("读取 {}.{} 可空性失败：{}", TABLE, column, e.getMessage());
        }
        return notNull.get();
    }
}
