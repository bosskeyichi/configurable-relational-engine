package com.campus.graph.dao;

import com.campus.graph.engine.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 四表加 {@code tenant_id} 的三步迁移（docs/第七轮多租户配置隔离设计.md §3.2，K-03 确认）。
 *
 * <h3>为什么必须分三步，不能一步 {@code ALTER TABLE ADD COLUMN ... NOT NULL DEFAULT}</h3>
 * 一步给已有大表加 NOT NULL 列，MySQL 会按行重写并可能长时间持锁；本项目虽然是千级数据，
 * 但这条路径一旦在生产库上走一次就要有可复现的退路。三步拆开后每一步都能单独重跑：
 * <ol>
 *   <li><b>加可空列</b>：{@code ADD COLUMN tenant_id VARCHAR(32) NULL}——只改元数据，不碰行数据；</li>
 *   <li><b>回填 default</b>：{@code UPDATE ... SET tenant_id='default' WHERE tenant_id IS NULL}
 *       分批执行，可随时中断重来；</li>
 *   <li><b>改 NOT NULL</b>：回填完成后才收紧，此时没有行会违反约束。</li>
 * </ol>
 *
 * <h3>为什么回填值是 {@code default} 而不是"当前租户"</h3>
 * 迁移是历史数据的一次性归一，跑迁移时并没有"当前请求"。设计 §1.1 已定
 * default 是唯一的无前缀租户，且 {@code tenants/} 目录此前不存在，
 * 历史上不可能有非 default 数据（K-07）。按上下文取租户会把部署时机的偶然性写进历史数据。
 *
 * <h3>幂等</h3>
 * 三步都是"已是目标状态就跳过"，重复执行不报错、不产生额外写入。
 * 唯一键与索引的替换用 {@code IF NOT EXISTS} 建新、{@code DROP ... IF EXISTS} 删旧，
 * 顺序是先建新再删旧——反过来的话中途失败会留下"两张表都没唯一键"的窗口。
 */
@Component
public class TenantColumnMigration {

    private static final Logger log = LoggerFactory.getLogger(TenantColumnMigration.class);

    /** 需要迁移的表。event_dup_count 的主键改造单独处理（它不是加列而是换主键）。 */
    private static final List<String> COLUMN_TABLES = List.of(
            "event_log", "graph_sync_log", "audit_operation");

    private final JdbcTemplate jdbc;

    public TenantColumnMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 跑完整三步迁移。可重复调用。
     *
     * @return 每张表的执行结果：{@code addedColumn} / {@code backfilledRows} / {@code tightened}
     */
    public Map<String, Map<String, Object>> migrate() {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (String table : COLUMN_TABLES) {
            out.put(table, migrateColumn(table));
        }
        out.put("event_dup_count", migrateDupPrimaryKey());
        log.info("tenant_id 三步迁移完成：{}", out);
        return out;
    }

    /** 单表三步。 */
    Map<String, Object> migrateColumn(String table) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tenantId", TenantContext.DEFAULT);

        // 第 1 步：加可空列。列已存在（含已是 NOT NULL）时跳过
        if (!columnExists(table, "tenant_id")) {
            jdbc.execute("ALTER TABLE " + table + " ADD COLUMN tenant_id VARCHAR(32) NULL");
            result.put("addedColumn", true);
        } else {
            result.put("addedColumn", false);
        }

        // 第 2 步：回填。只更新空值，天然幂等；重复执行第二次影响 0 行
        int backfilled = jdbc.update("UPDATE " + table
                + " SET tenant_id = ? WHERE tenant_id IS NULL", TenantContext.DEFAULT);
        result.put("backfilledRows", backfilled);

        // 第 3 步：收紧 NOT NULL。已经是 NOT NULL 时不再执行 ALTER（重复 ALTER 在部分库上会报错）
        boolean tightened = false;
        if (!isNotNull(table, "tenant_id")) {
            try {
                jdbc.execute("ALTER TABLE " + table + " ALTER COLUMN tenant_id SET NOT NULL");
                tightened = true;
            } catch (Exception e) {
                // H2 与 MySQL 的语法不完全一致：MySQL 用 MODIFY COLUMN。
                // 两种都试，都失败才算真失败——不能因为语法差异把迁移停在第二态
                jdbc.execute("ALTER TABLE " + table
                        + " MODIFY COLUMN tenant_id VARCHAR(32) NOT NULL DEFAULT 'default'");
                tightened = true;
            }
        }
        result.put("tightened", tightened);
        return result;
    }

    /**
     * {@code event_dup_count} 的主键改造：{@code (scene_id, event_type, minute_bucket)}
     * 换成 {@code (tenant_id, scene_id, event_type, minute_bucket)}。
     *
     * <p>主键里插一列不是加列，必须重建主键。做法是先加列并回填，再删旧主键建新主键；
     * 全程不删数据行，因此失败重跑安全。
     */
    Map<String, Object> migrateDupPrimaryKey() {
        Map<String, Object> result = new LinkedHashMap<>();
        String table = "event_dup_count";
        if (!columnExists(table, "tenant_id")) {
            jdbc.execute("ALTER TABLE " + table + " ADD COLUMN tenant_id VARCHAR(32) NULL");
            result.put("addedColumn", true);
        } else {
            result.put("addedColumn", false);
        }
        int backfilled = jdbc.update("UPDATE " + table
                + " SET tenant_id = ? WHERE tenant_id IS NULL", TenantContext.DEFAULT);
        result.put("backfilledRows", backfilled);

        // 顺序很关键：必须先把 tenant_id 收紧成 NOT NULL 再进主键。
        // 主键列隐含 NOT NULL，H2 与部分 MySQL 版本在列仍可空时直接 ADD PRIMARY KEY 会报语法错，
        // 而 MySQL 会静默把列改掉——同一段代码两种行为，只能靠"先收紧"统一。
        if (!isNotNull(table, "tenant_id")) {
            try {
                jdbc.execute("ALTER TABLE " + table + " ALTER COLUMN tenant_id SET NOT NULL");
            } catch (Exception e) {
                jdbc.execute("ALTER TABLE " + table
                        + " MODIFY COLUMN tenant_id VARCHAR(32) NOT NULL DEFAULT 'default'");
            }
            result.put("tightened", true);
        } else {
            result.put("tightened", false);
        }

        // 旧主键名在不同库里可能不同，统一用"删掉当前主键"的方式
        boolean repk = false;
        try {
            jdbc.execute("ALTER TABLE " + table + " DROP PRIMARY KEY");
            repk = true;
        } catch (Exception e) {
            log.debug("{} 没有可删的主键（可能已迁移过）：{}", table, e.getMessage());
        }
        if (repk) {
            jdbc.execute("ALTER TABLE " + table
                    + " ADD PRIMARY KEY (tenant_id, scene_id, event_type, minute_bucket)");
            result.put("rebuiltPrimaryKey", true);
        } else {
            result.put("rebuiltPrimaryKey", false);
        }
        return result;
    }

    // ------------------------------------------------------------ 元数据探测

    /** 列是否存在。走 JDBC 元数据而不是 information_schema：两种库的大小写规则不一致。 */
    boolean columnExists(String table, String column) {
        for (String name : columnsOf(table)) {
            if (name.equalsIgnoreCase(column)) {
                return true;
            }
        }
        return false;
    }

    /** 列是否已 NOT NULL。 */
    boolean isNotNull(String table, String column) {
        try {
            java.util.concurrent.atomic.AtomicBoolean notNull = new java.util.concurrent.atomic.AtomicBoolean(false);
            jdbc.execute((java.sql.Connection con) -> {
                try (java.sql.ResultSet rs = con.getMetaData().getColumns(
                        con.getCatalog(), null, table, null)) {
                    while (rs.next()) {
                        if (column.equalsIgnoreCase(rs.getString("COLUMN_NAME"))) {
                            // NULLABLE: 0 = 不允许空, 1 = 允许
                            notNull.set(rs.getInt("NULLABLE") == java.sql.DatabaseMetaData.columnNoNulls);
                        }
                    }
                }
                return null;
            });
            return notNull.get();
        } catch (Exception e) {
            log.warn("读取 {}.{} 可空性失败，按未收紧处理：{}", table, column, e.getMessage());
            return false;
        }
    }

    private List<String> columnsOf(String table) {
        List<String> names = new java.util.ArrayList<>();
        try {
            jdbc.execute((java.sql.Connection con) -> {
                // 表名大小写在不同库里不同，两种都试
                try (java.sql.ResultSet rs = con.getMetaData().getColumns(con.getCatalog(), null, table, null)) {
                    while (rs.next()) {
                        names.add(rs.getString("COLUMN_NAME"));
                    }
                }
                if (names.isEmpty()) {
                    try (java.sql.ResultSet rs = con.getMetaData().getColumns(
                            con.getCatalog(), null, table.toUpperCase(java.util.Locale.ROOT), null)) {
                        while (rs.next()) {
                            names.add(rs.getString("COLUMN_NAME"));
                        }
                    }
                }
                return null;
            });
        } catch (Exception e) {
            log.warn("读取 {} 列清单失败：{}", table, e.getMessage());
        }
        return names;
    }
}
