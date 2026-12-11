package com.campus.ai.nlp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 时间解析骨架的口径测试（对应 docs/第八轮GraphRAG落地方案.md §7 的 G-01～G-10）。
 *
 * <p>基准时刻一律显式传入，不读系统时钟：否则同一条用例跨天跑会变红，
 * 那种红是环境问题不是代码问题，排查成本高且没有收益。
 */
class RuleBasedTimeParserTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /** 2026-11-25 是周三，作为固定基准方便推算"上周三"。 */
    private static final Instant ANCHOR = LocalDateTime.of(2026, 11, 25, 10, 0).atZone(ZONE).toInstant();

    private final RuleBasedTimeParser parser = new RuleBasedTimeParser();

    private Instant at(int y, int m, int d, int h, int min) {
        return LocalDateTime.of(y, m, d, h, min).atZone(ZONE).toInstant();
    }

    // ---------------------------------------------------------------- G-01/G-02

    @Test
    @DisplayName("G-01 绝对日期：2026-11-20 覆盖当日整天")
    void absoluteDate() {
        TimeParseResult r = parser.parse("查 2026-11-20 的记录", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals(at(2026, 11, 20, 0, 0), r.from());
        assertEquals(at(2026, 11, 21, 0, 0).minusNanos(1_000_000), r.to());
    }

    @Test
    @DisplayName("G-02 相对日：昨天跨月边界正确")
    void relativeDayAcrossMonth() {
        Instant anchor = LocalDateTime.of(2026, 12, 1, 9, 0).atZone(ZONE).toInstant();
        TimeParseResult r = parser.parse("昨天的数据", anchor, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals(at(2026, 11, 30, 0, 0), r.from());
    }

    // ---------------------------------------------------------------- G-03/G-04

    @Test
    @DisplayName("G-03 上周三：落在上一周的周三，不落到本周")
    void lastWeekWednesday() {
        TimeParseResult r = parser.parse("上周三", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        // anchor 2026-11-25 周三 -> 上周三 = 2026-11-18
        assertEquals(at(2026, 11, 18, 0, 0), r.from());
    }

    @Test
    @DisplayName("G-04 最近 7 天：起止相差 7×24 小时")
    void recentWindow() {
        TimeParseResult r = parser.parse("最近7天", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals(ANCHOR.minusSeconds(7 * 24 * 3600L), r.from());
        assertEquals(ANCHOR, r.to());
    }

    @Test
    @DisplayName("G-04 补充：中文数字与半小时也认")
    void recentWindowVariants() {
        assertEquals(ANCHOR.minusSeconds(3 * 3600L), parser.parse("过去三小时", ANCHOR, ZONE).from());
        assertEquals(ANCHOR.minusSeconds(1800), parser.parse("最近半小时", ANCHOR, ZONE).from());
    }

    // ---------------------------------------------------------------- G-05/G-09

    @Test
    @DisplayName("G-05 时段词：下午三点解析为 15:00 起的一小时")
    void periodWithHour() {
        TimeParseResult r = parser.parse("昨天下午三点", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals(at(2026, 11, 24, 15, 0), r.from());
        assertEquals(at(2026, 11, 24, 16, 0).minusNanos(1), r.to());
    }

    @Test
    @DisplayName("G-09 强度排序：日与时刻都要正确，不取整句最长匹配")
    void dayAndTimeCombined() {
        TimeParseResult r = parser.parse("上周三下午三点", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals(at(2026, 11, 18, 15, 0), r.from());
        assertEquals("REL_WEEK", r.ruleCode(), "应命中周规则而不是退化成其它类别");
        assertNotNull(r.matchedText());
        assertTrue(r.matchedText().length() < "上周三下午三点".length() || r.matchedText().contains("周"),
                "命中的应是日期片段而不是整句：" + r.matchedText());
    }

    // ---------------------------------------------------------------- G-06/G-07

    @Test
    @DisplayName("G-06 指代不明走 CLARIFY，且给出可展示的澄清问题")
    void ambiguousGoesClarify() {
        TimeParseResult r = parser.parse("那天他接的单", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.CLARIFY, r.status());
        assertNotNull(r.clarifyQuestion());
        assertTrue(r.clarifyQuestion().contains("哪一段时间"));
        // 不能悄悄降级成 UNSUPPORTED，否则前端会当"没提时间"处理
        assertNull(r.from());
    }

    @Test
    @DisplayName("G-07 无时间表达：UNSUPPORTED，由调用方套默认窗口")
    void noTimeExpression() {
        assertEquals(TimeParseResult.Status.UNSUPPORTED, parser.parse("张三最近怎么样", ANCHOR, ZONE).status());
        assertEquals(TimeParseResult.Status.UNSUPPORTED, parser.parse("", ANCHOR, ZONE).status());
        assertEquals(TimeParseResult.Status.UNSUPPORTED, parser.parse(null, ANCHOR, ZONE).status());
    }

    // ---------------------------------------------------------------- G-08/G-10

    @Test
    @DisplayName("G-08 时区固定：同一文本在 Asia/Shanghai 下结果稳定")
    void zoneIsStable() {
        TimeParseResult a = parser.parse("今天", ANCHOR, ZONE);
        TimeParseResult b = parser.parse("今天", ANCHOR, ZONE);
        assertEquals(a.from(), b.from());
        assertEquals(a.to(), b.to());
    }

    @Test
    @DisplayName("G-10 基准时刻注入：换 anchor 结果随之变化，不读系统时钟")
    void anchorDrivesResult() {
        Instant other = LocalDateTime.of(2027, 3, 15, 8, 0).atZone(ZONE).toInstant();
        assertEquals(at(2026, 11, 24, 0, 0), parser.parse("昨天", ANCHOR, ZONE).from());
        assertEquals(at(2027, 3, 14, 0, 0), parser.parse("昨天", other, ZONE).from());
    }

    // ---------------------------------------------------------------- 结果构造约束

    @Test
    @DisplayName("三态构造校验：RESOLVED 必须有起止，CLARIFY 必须有澄清问题")
    void resultInvariants() {
        assertThrows(IllegalArgumentException.class,
                () -> new TimeParseResult(TimeParseResult.Status.RESOLVED, null, null, "x", "R", null));
        assertThrows(IllegalArgumentException.class,
                () -> new TimeParseResult(TimeParseResult.Status.CLARIFY, null, null, "x", "R", "  "));
        assertThrows(IllegalArgumentException.class,
                () -> TimeParseResult.resolved(null, ANCHOR, "x", "R"));
    }

    @Test
    @DisplayName("中文数字：0-99 覆盖，非法输入返回 -1 而不是猜一个数")
    void chineseNumberRules() {
        assertEquals(7, RuleBasedTimeParser.chineseNumber("七"));
        assertEquals(10, RuleBasedTimeParser.chineseNumber("十"));
        assertEquals(23, RuleBasedTimeParser.chineseNumber("二十三"));
        assertEquals(12, RuleBasedTimeParser.chineseNumber("12"));
        assertEquals(-1, RuleBasedTimeParser.chineseNumber("abc"));
        assertEquals(-1, RuleBasedTimeParser.chineseNumber(""));
    }

    // ---------------------------------------------------------------- 日期区间（t40）

    /**
     * 区间解析的五类边界。
     *
     * <p>这批用例存在的理由：改之前 `parseAbsolute` 对日期正则只 `find()` 一次，
     * 「11月20日到11月25日」被静默截成 11-20 一整天，而 status 仍是 RESOLVED、
     * 澄清为空——用户看不出只查了一天。下面第一、二、三条锁住"必须覆盖整段"，
     * 第四、五条锁住"残缺不能退化成单日"。
     */

    @Test
    @DisplayName("区间 X到Y：「11月20日到11月25日」覆盖 20 日起到 25 日末，不是单日")
    void rangeCnDao() {
        TimeParseResult r = parser.parse("11月20日到11月25日这个学生的变化", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals("ABS_RANGE", r.ruleCode());
        assertEquals(at(2026, 11, 20, 0, 0), r.from());
        assertEquals(at(2026, 11, 26, 0, 0).minusNanos(1_000_000), r.to());
    }

    @Test
    @DisplayName("区间 X至Y：「11月20日至11月25日」与「到」等价")
    void rangeCnZhi() {
        TimeParseResult r = parser.parse("11月20日至11月25日的记录", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals(at(2026, 11, 20, 0, 0), r.from());
        assertEquals(at(2026, 11, 26, 0, 0).minusNanos(1_000_000), r.to());
    }

    @Test
    @DisplayName("区间 X-Y：ISO 双日期「2026-11-20-2026-11-25」不被减号自身拆错")
    void rangeIsoDash() {
        TimeParseResult r = parser.parse("2026-11-20-2026-11-25 的选课变化", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals(at(2026, 11, 20, 0, 0), r.from());
        assertEquals(at(2026, 11, 26, 0, 0).minusNanos(1_000_000), r.to());
    }

    @Test
    @DisplayName("只有单日：不带连接词时仍是单日整天，行为不变")
    void singleDayUnchanged() {
        TimeParseResult r = parser.parse("11月20日这个学生的变化", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals("ABS_DATE", r.ruleCode());
        assertEquals(at(2026, 11, 20, 0, 0), r.from());
        assertEquals(at(2026, 11, 21, 0, 0).minusNanos(1_000_000), r.to());
    }

    @Test
    @DisplayName("区间不完整：有连接词但只给一端 → CLARIFY，绝不退化成单日")
    void incompleteRangeClarifies() {
        TimeParseResult r = parser.parse("11月20日到", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.CLARIFY, r.status(),
                "残缺区间必须澄清；退化成单日就是又一次静默截断");
        assertEquals("RANGE_INCOMPLETE", r.ruleCode());
        assertNotNull(r.clarifyQuestion());
        assertNull(r.from());
        assertNull(r.to());
    }

    @Test
    @DisplayName("区间端点倒置自动交换，不报错也不返回空")
    void reversedRangeSwaps() {
        TimeParseResult r = parser.parse("11月25日到11月20日", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals(at(2026, 11, 20, 0, 0), r.from());
        assertEquals(at(2026, 11, 26, 0, 0).minusNanos(1_000_000), r.to());
    }

    @Test
    @DisplayName("带年份中文区间：「2025年10月1日到2025年10月31日」按写下的年份解析")
    void rangeCnWithYear() {
        TimeParseResult r = parser.parse("2025年10月1日到2025年10月31日这个学生有什么变化", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals("ABS_RANGE", r.ruleCode());
        assertEquals(at(2025, 10, 1, 0, 0), r.from(),
                "用户写了 2025 年，不能被套成基准时刻所在年份");
        assertEquals(at(2025, 11, 1, 0, 0).minusNanos(1_000_000), r.to());
    }

    @Test
    @DisplayName("带年份中文单日：「2025年10月1日」不被 CN_DATE 降级成当年同日")
    void singleDayCnWithYear() {
        TimeParseResult r = parser.parse("2025年10月1日的记录", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals("ABS_DATE", r.ruleCode());
        assertEquals(at(2025, 10, 1, 0, 0), r.from());
        assertEquals(at(2025, 10, 2, 0, 0).minusNanos(1_000_000), r.to());
    }

    @Test
    @DisplayName("带年份残缺区间仍澄清：「2025年10月1日到」不能退化成单日")
    void incompleteYearRangeClarifies() {
        TimeParseResult r = parser.parse("2025年10月1日到", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.CLARIFY, r.status());
        assertEquals("RANGE_INCOMPLETE", r.ruleCode());
    }

    @Test
    @DisplayName("相对窗口仍优先于区间：最近7天不被误判成区间")
    void recentStillWins() {
        TimeParseResult r = parser.parse("最近7天有什么变化", ANCHOR, ZONE);
        assertEquals(TimeParseResult.Status.RESOLVED, r.status());
        assertEquals("REL_RECENT", r.ruleCode());
    }
}
