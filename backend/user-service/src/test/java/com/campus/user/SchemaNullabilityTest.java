package com.campus.user;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 建表脚本的结构断言（第十六轮 t34 确认 ①）。
 *
 * <h3>为什么直接跑 schema 文件而不是断言 SQL 文本</h3>
 * 断言文本（{@code assertTrue(sql.contains("tag_name VARCHAR(32),"))}）只证明「文件里这么写」，
 * 证明不了「数据库接受这个定义」。而 {@code DROP NOT NULL} 这类改动的风险恰恰在后者：
 * H2 与 PostgreSQL 对可空列的默认行为有差异，语法对不代表能建出来。
 *
 * <p>这里把真实的 {@code pg-schema-user.sql} 灌进 H2（PG 兼容模式），再查
 * {@code information_schema} 读回列的 is_nullable。建不出来会直接失败，
 * 建出来但仍是 NOT NULL 也会失败。
 */
class SchemaNullabilityTest {

    /**
     * 可空列的判定：{@code tag_name} 必须是 nullable。
     *
     * <p>为什么它必须可空：展示名已改由场景配置提供（t34），本列只保留历史值供追溯。
     * 保留 {@code NOT NULL} 会逼未来的写入方「必须编一个名字」，等于诱导继续写这个字段。
     */
    @Test
    @DisplayName("portrait_tag.tag_name 可空：展示名改由配置提供后，本列不再强制有值")
    void tagNameIsNullable() throws Exception {
        Path schema = locate("backend/user-service/src/main/resources/db/pg-schema-user.sql");
        assertNotNull(schema, "找不到 pg-schema-user.sql");

        try (Connection conn = DriverManager.getConnection(
                "jdbc:h2:mem:schema_null_" + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
                "sa", "")) {
            // 脚本按 PostgreSQL 方言写，H2 的 PG 兼容模式能接受；不能接受时这里会抛，
            // 那本身就是个值得知道的事实（说明脚本与方言绑定）
            runDdl(conn, schema);
            String nullable = columnNullable(conn, "portrait_tag", "tag_name");
            assertEquals("YES", nullable,
                    "tag_name 必须可空——保留 NOT NULL 会诱导未来写入方编造名字");
        }
    }

    /**
     * 回归防线：{@code tag_code} 与 {@code student_id} 仍必须非空。
     *
     * <p>去掉一个 NOT NULL 时最容易顺手把邻近的也去掉。这两列是业务主键的一部分，
     * 允许为空会让「哪个学生的哪个标签」变得无法确定。
     */
    @Test
    @DisplayName("tag_code / student_id 仍非空：去掉 tag_name 的约束不该波及业务主键")
    void keyColumnsStayNotNull() throws Exception {
        Path schema = locate("backend/user-service/src/main/resources/db/pg-schema-user.sql");
        assertNotNull(schema, "找不到 pg-schema-user.sql");

        try (Connection conn = DriverManager.getConnection(
                "jdbc:h2:mem:schema_key_" + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
                "sa", "")) {
            runDdl(conn, schema);
            assertEquals("NO", columnNullable(conn, "portrait_tag", "tag_code"));
            assertEquals("NO", columnNullable(conn, "portrait_tag", "student_id"));
        }
    }

    /** 三份建表脚本必须口径一致：业务库 PG、H2 自检、部署脚本。 */
    @Test
    @DisplayName("三份 schema 对 tag_name 的定义一致（都是可空）")
    void allSchemasAgree() throws Exception {
        for (String rel : new String[]{
                "backend/user-service/src/main/resources/db/pg-schema-user.sql",
                "backend/user-service/src/main/resources/db/h2-schema-user.sql",
                "deploy/db/02-schema-postgres.sql"}) {
            Path p = locate(rel);
            assertNotNull(p, "找不到 " + rel);
            String sql = Files.readString(p);
            // 逐行找 tag_name 的列定义，避免正则转义与跨行匹配的麻烦
            boolean found = false;
            for (String line : sql.lines().toList()) {
                String trimmed = line.trim();
                if (trimmed.startsWith("tag_name ")) {
                    found = true;
                    assertTrue(!trimmed.contains("NOT NULL"),
                            rel + " 里 tag_name 仍是 NOT NULL，与确认 ① 不一致：" + trimmed);
                }
            }
            assertTrue(found, rel + " 里没有找到 tag_name 列定义");
        }
    }

    /**
     * 只执行建表语句（CREATE ...），跳过种子数据。
     *
     * <p>为什么跳过：脚本后半段的 {@code ON CONFLICT ... DO UPDATE} 是 PostgreSQL 专有语法，
     * H2 的 PG 兼容模式也不支持。本测试要验的是<b>列定义</b>能不能建出来、建出来是否可空，
     * 与种子数据无关——为了跑通种子去改脚本方言，等于为了测试改被测对象。
     */
    /**
     * 只执行 {@code CREATE TABLE ... portrait_tag} 这一条语句。
     *
     * <p>为什么不跑整个脚本：脚本后半段是种子数据，用了 {@code ON CONFLICT ... DO UPDATE}
     * （PostgreSQL 专有，H2 的 PG 兼容模式也不支持）。为了跑通种子去改脚本方言，
     * 等于为了测试改被测对象。本测试只关心这一张表的列定义，就只执行这一条。
     */
    private static void runDdl(Connection conn, Path schema) throws Exception {
        java.util.List<String> lines = Files.readAllLines(schema);
        StringBuilder sql = new StringBuilder();
        boolean inTagTable = false;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("CREATE TABLE") && trimmed.contains("portrait_tag")) {
                inTagTable = true;
            }
            if (inTagTable) {
                sql.append(line).append('\n');
                if (trimmed.equals(");")) {
                    break;
                }
            }
        }
        String ddl = sql.toString();
        assertTrue(ddl.contains("portrait_tag"), "脚本里找不到 portrait_tag 的建表语句");
        try (Statement st = conn.createStatement()) {
            st.execute(ddl);
        }
    }

    private static String columnNullable(Connection conn, String table, String column) throws Exception {
        try (ResultSet rs = conn.getMetaData().getColumns(null, null, table, column)) {
            if (rs.next()) {
                return rs.getString("IS_NULLABLE");
            }
        }
        throw new AssertionError("表 " + table + " 没有列 " + column);
    }

    /** 测试工作目录可能是模块根也可能是仓库根，两处都找。 */
    private static Path locate(String repoRelative) {
        for (String prefix : new String[]{"../../", "../", ""}) {
            Path p = Path.of(prefix + repoRelative);
            if (Files.exists(p)) {
                return p;
            }
        }
        return null;
    }
}
