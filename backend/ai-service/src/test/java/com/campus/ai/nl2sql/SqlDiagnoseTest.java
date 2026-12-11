package com.campus.ai.nl2sql;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * L4 诊断信息保真的回归测试。
 *
 * <p>这批用例锁的是一个真实的排查事故：应用层只看到 {@code bad SQL grammar []}，
 * 于是把根因误判成「传了空 SQL」，而实际执行的 SQL 有 171 个字符、
 * 真实原因是 PG 的 42703（列不存在）/ 42883（类型不匹配）。
 * 诊断在 L4 被 {@code e.getMessage()} 抹掉，下游所有重试与修正都建立在错误前提上。
 *
 * <p>为什么用真实 {@link SQLException} 而不是 Mockito 桩：本类要验证的正是
 * 「从异常链里挖字段」这段逻辑，桩只会重复我自己的假设。这里构造的是与 JDBC 驱动
 * 同形状的异常对象（含 cause 链、SQLState），不是 JDBC 连接本身——真连数据库
 * 会让单测依赖本机 PG 状态，跨机器必红。
 */
class SqlDiagnoseTest {

    @Test
    @DisplayName("SQLState 与数据库原文必须进诊断：不再只剩 bad SQL grammar []")
    void keepsStateAndDbMessage() {
        SQLException inner = new SQLException("错误: 字段 sp.club_id 不存在", "42703");
        RuntimeException wrapped = new RuntimeException("StatementCallback; bad SQL grammar []", inner);

        String d = ReadOnlySqlExecutor.diagnose(wrapped, "SELECT club_id FROM v_student_portrait SP");

        assertTrue(d.contains("42703"), "SQLState 不能丢，它是分类错误的唯一可靠依据：" + d);
        assertTrue(d.contains("sp.club_id"), "数据库原文要保留，模型才能知道哪一列错了：" + d);
        assertFalse(d.contains("bad SQL grammar []"),
                "Spring 那条不含 SQL 的替代消息不应作为主诊断：" + d);
    }

    @Test
    @DisplayName("诊断必须带上出错 SQL，模型才能看到自己写了什么")
    void includesSql() {
        SQLException inner = new SQLException("syntax error", "42601");
        String sql = "SELECT club_id, club_name, COUNT(student_id) AS student_count "
                + "FROM v_student_portrait SP JOIN v_club_stats CS ON SP.club_id = CS.club_id";

        String d = ReadOnlySqlExecutor.diagnose(new RuntimeException(inner), sql);

        assertTrue(d.contains("SELECT club_id"), "SQL 片段要在诊断里：" + d);
        assertTrue(d.contains("42601"), d);
    }

    @Test
    @DisplayName("超长 SQL 截断但保留前缀，不把整条语句灌进日志与模型上下文")
    void truncatesLongSql() {
        String sql = "SELECT " + "x".repeat(1000) + " FROM v_club_stats";
        SQLException inner = new SQLException("boom", "42000");

        String d = ReadOnlySqlExecutor.diagnose(new RuntimeException(inner), sql);

        assertTrue(d.length() < 700, "诊断长度要有界，实际 " + d.length());
        assertTrue(d.contains("…"), "截断要有明显标记：" + d);
    }

    @Test
    @DisplayName("无 SQLException 时如实说明驱动未提供，不编造状态码")
    void noSqlExceptionDegradesHonestly() {
        RuntimeException plain = new IllegalStateException("连接池已关闭");

        String d = ReadOnlySqlExecutor.diagnose(plain, "SELECT 1 FROM v_club_stats");

        assertTrue(d.contains("未知"), "拿不到 SQLState 就说未知，不能填一个像样的码：" + d);
        assertTrue(d.contains("驱动未提供"), d);
        assertTrue(d.contains("SELECT 1"), "仍然要带上 SQL，便于人工核对：" + d);
    }

    @Test
    @DisplayName("SQL 为 null 时标注无，不抛二次异常")
    void nullSqlSafe() {
        String d = ReadOnlySqlExecutor.diagnose(new SQLException("x", "42000"), null);
        assertTrue(d.contains("（无）"), d);
    }

    @Test
    @DisplayName("cause 链多层包裹仍能取到最内层 SQLState")
    void digsThroughCauseChain() {
        SQLException root = new SQLException("字段不存在", "42703");
        RuntimeException l1 = new RuntimeException("第一层", root);
        RuntimeException l2 = new RuntimeException("第二层", l1);

        String d = ReadOnlySqlExecutor.diagnose(l2, "SELECT 1 FROM v_club_stats");

        assertTrue(d.contains("42703"), "三层包裹也要挖到底：" + d);
        assertTrue(d.contains("字段不存在"), d);
    }
}
