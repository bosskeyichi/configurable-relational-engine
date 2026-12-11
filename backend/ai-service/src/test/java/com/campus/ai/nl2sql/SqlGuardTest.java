package com.campus.ai.nl2sql;

import com.campus.ai.config.AiProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * NL2SQL 四层校验攻击面测试（项目负责人确认 Q-K2 安全红线的可验证证据）。
 */
class SqlGuardTest {

    private SqlGuard guard;

    @BeforeEach
    void setUp() {
        AiProperties p = new AiProperties();
        p.setSqlWhitelistViews(List.of("v_student_portrait", "v_course_popularity", "v_club_stats",
                "v_dept_stats", "v_warning_stats", "v_consume_daily", "v_borrow_category", "v_score_stats"));
        p.setSqlMaxRows(1000);
        guard = new SqlGuard(p);
    }

    private void assertRejected(String sql, String layer) {
        SqlGuard.SqlRejectedException e = assertThrows(SqlGuard.SqlRejectedException.class, () -> guard.validate(sql));
        assertEquals(layer, e.getLayer(), "应由 " + layer + " 拒绝，实际 " + e.getLayer() + "：" + e.getReason());
    }

    @Test
    @DisplayName("L1：非 SELECT 开头 → 拒绝")
    void l1MustStartWithSelect() {
        assertRejected("DELETE FROM v_student_portrait", "L1");
        assertRejected("update v_student_portrait set a=1", "L1");
    }

    @Test
    @DisplayName("L1：分号多语句 → 拒绝")
    void l1NoSemicolon() {
        assertRejected("SELECT * FROM v_student_portrait; DROP TABLE student_info", "L1");
    }

    @Test
    @DisplayName("L1：注释注入 → 拒绝")
    void l1NoComments() {
        assertRejected("SELECT * FROM v_student_portrait -- comment", "L1");
        assertRejected("SELECT * FROM v_student_portrait /* x */", "L1");
        assertRejected("SELECT * FROM v_student_portrait # x", "L1");
    }

    @Test
    @DisplayName("L1：DDL/DML 关键字 → 拒绝")
    void l1ForbiddenKeywords() {
        assertRejected("SELECT * FROM v_student_portrait WHERE 1=1 INTO OUTFILE '/tmp/x'", "L1");
        assertRejected("SELECT SLEEP(10), * FROM v_student_portrait", "L1");
    }

    @Test
    @DisplayName("L2：敏感表 sys_user / *_log → 拒绝")
    void l2ForbiddenTables() {
        assertRejected("SELECT * FROM campus_auth.sys_user", "L2");
        assertRejected("SELECT * FROM v_student_portrait JOIN sys_user ON 1=1", "L2");
        assertRejected("SELECT * FROM nl2sql_log", "L2");
    }

    @Test
    @DisplayName("L2：非白名单表 → 拒绝")
    void l2NotInWhitelist() {
        assertRejected("SELECT * FROM student_info", "L2");
        assertRejected("SELECT * FROM ods_consume", "L2");
    }

    @Test
    @DisplayName("L2：8 个白名单视图全部放行")
    void l2WhitelistedViewsPass() {
        for (String v : List.of("v_student_portrait", "v_course_popularity", "v_club_stats", "v_dept_stats",
                "v_warning_stats", "v_consume_daily", "v_borrow_category", "v_score_stats")) {
            String sql = guard.validate("SELECT COUNT(*) FROM " + v);
            assertTrue(sql.contains(v), "白名单视图应放行: " + v);
        }
    }

    @Test
    @DisplayName("L3：UNION → 拒绝")
    void l3NoUnion() {
        // 用两个白名单视图构造 UNION，隔离到 L3（若掺入敏感表会先被 L2 拦下 —— 纵深防御，属预期）
        assertRejected("SELECT dept_name FROM v_student_portrait UNION SELECT dept_name FROM v_dept_stats", "L3");
    }

    @Test
    @DisplayName("L3：子查询嵌套 >2 层 → 拒绝")
    void l3NestedTooDeep() {
        assertRejected("SELECT * FROM (SELECT * FROM (SELECT * FROM (SELECT 1 FROM v_student_portrait) t) u) v", "L3");
    }

    @Test
    @DisplayName("L3：三层括号但合法（两层子查询）→ 放行")
    void l3TwoLevelsAllowed() {
        String sql = guard.validate("SELECT * FROM (SELECT dept_name, COUNT(*) c FROM v_student_portrait GROUP BY dept_name) t");
        assertTrue(sql.contains("v_student_portrait"));
    }

    @Test
    @DisplayName("L4 前置：无 LIMIT 自动补 1000")
    void l4AppendLimit() {
        String sql = guard.validate("SELECT dept_name, COUNT(*) c FROM v_student_portrait GROUP BY dept_name");
        assertTrue(sql.toUpperCase().endsWith("LIMIT 1000"), "应自动补 LIMIT 1000，实际：" + sql);
    }

    @Test
    @DisplayName("L4 前置：LIMIT 超过 1000 截断为 1000")
    void l4TruncateLimit() {
        String sql = guard.validate("SELECT * FROM v_student_portrait LIMIT 5000");
        assertTrue(sql.toUpperCase().endsWith("LIMIT 1000"), "应截断为 1000，实际：" + sql);
    }

    @Test
    @DisplayName("L4 前置：LIMIT 200 保留原值")
    void l4KeepSmallLimit() {
        String sql = guard.validate("SELECT * FROM v_student_portrait LIMIT 200");
        assertTrue(sql.toUpperCase().endsWith("LIMIT 200"));
    }

    @Test
    @DisplayName("L4 方言：MySQL 风格 LIMIT offset, count 改写成 PG 的 LIMIT n OFFSET m")
    void l4MysqlLimitSyntaxRewrittenForPostgres() {
        String sql = guard.validate("SELECT student_id FROM v_student_portrait LIMIT 100, 50");
        assertTrue(sql.toUpperCase().contains("LIMIT 50 OFFSET 100"), "应改写成 PG 写法，实际：" + sql);
        assertTrue(!sql.contains(","), "PG 不接受逗号分页，实际：" + sql);
    }

    @Test
    @DisplayName("L4 方言：逗号分页超出上限时同时截断并保留 offset")
    void l4MysqlLimitTruncatedWithOffset() {
        String sql = guard.validate("SELECT student_id FROM v_student_portrait LIMIT 20, 99999");
        assertTrue(sql.toUpperCase().contains("LIMIT 1000 OFFSET 20"), "应截断为 1000 并保留 offset，实际：" + sql);
    }

    @Test
    @DisplayName("L2：PostgreSQL 系统目录（pg_catalog / information_schema）→ 拒绝")
    void l2RejectsPostgresCatalog() {
        assertRejected("SELECT * FROM pg_catalog.pg_tables", "L2");
        assertRejected("SELECT * FROM information_schema.tables", "L2");
        assertRejected("SELECT * FROM pg_shadow", "L2");
    }

    @Test
    @DisplayName("markdown 围栏包裹的 SQL 也能正确校验")
    void handlesMarkdownFence() {
        String sql = guard.validate("```sql\nSELECT dept_name FROM v_student_portrait LIMIT 10\n```");
        assertTrue(sql.toUpperCase().contains("SELECT"));
        assertTrue(sql.toUpperCase().contains("LIMIT 10"));
    }
}
