package com.campus.realtime.core.rule;

import com.campus.realtime.core.model.DailyConsume;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「连续 3 天低消费」口径回归测试 —— 逐条对齐项目负责人确认 Q-E。
 *
 * <p>覆盖边界：=10.00 不报警、9.99 报警、无消费计 0 并计入、缺失日不跳过、规则停用不报警、
 * 当日不计入窗口、窗口日期顺序正确。</p>
 */
class LowConsumeRuleTest {

    private static final long SID = 20210001L;
    private static final LocalDate BIZ = LocalDate.of(2026, 11, 23);

    private final LowConsumeRule rule = new LowConsumeRule(RuleConfig.defaultLowConsumeRule());

    private static Map<LocalDate, DailyConsume> daily(String d1, String d2, String d3) {
        Map<LocalDate, DailyConsume> m = new HashMap<>();
        m.put(BIZ.minusDays(3), new DailyConsume(SID, BIZ.minusDays(3), new BigDecimal(d1), 1));
        m.put(BIZ.minusDays(2), new DailyConsume(SID, BIZ.minusDays(2), new BigDecimal(d2), 1));
        m.put(BIZ.minusDays(1), new DailyConsume(SID, BIZ.minusDays(1), new BigDecimal(d3), 1));
        return m;
    }

    @Test
    @DisplayName("三天均低于 10.00 → 命中 HIGH")
    void shouldHitWhenAllThreeDaysBelow() {
        Optional<WarningCandidate> c = rule.evaluate(SID, BIZ, daily("8.50", "6.00", "9.99"));
        assertTrue(c.isPresent(), "三天均 <10.00 必须命中");
        assertEquals("LOW_CONSUME_3D", c.get().getRuleCode());
        assertEquals("HIGH", c.get().getLevel().name());
        assertEquals(BIZ, c.get().getBizDate());
    }

    @Test
    @DisplayName("恰好 =10.00 严格小于判定 → 不报警")
    void shouldNotHitWhenExactlyTen() {
        assertFalse(rule.evaluate(SID, BIZ, daily("8.50", "6.00", "10.00")).isPresent(),
                "=10.00 不满足严格小于，不得报警");
    }

    @Test
    @DisplayName("某天 10.01 超过门槛 → 不报警")
    void shouldNotHitWhenOneDayAbove() {
        assertFalse(rule.evaluate(SID, BIZ, daily("8.50", "10.01", "6.00")).isPresent());
    }

    @Test
    @DisplayName("完全无消费记录 → 计 0 元并计入，命中")
    void shouldHitWhenNoConsumeAtAll() {
        Optional<WarningCandidate> c = rule.evaluate(SID, BIZ, new HashMap<>());
        assertTrue(c.isPresent(), "三天无任何消费必须命中（按 0 元计）");
        assertEquals(0, new BigDecimal("0.00").compareTo(c.get().getAmounts().get(0)));
        assertEquals(0, new BigDecimal("0.00").compareTo(c.get().getAmounts().get(2)));
    }

    @Test
    @DisplayName("缺失日不跳过：仅有一天有记录且 >=10 → 不报警")
    void shouldNotSkipMissingDays() {
        Map<LocalDate, DailyConsume> m = new HashMap<>();
        m.put(BIZ.minusDays(2), new DailyConsume(SID, BIZ.minusDays(2), new BigDecimal("25.00"), 2));
        assertFalse(rule.evaluate(SID, BIZ, m).isPresent(), "中间日 25 元，说明有消费能力，不报警");
    }

    @Test
    @DisplayName("窗口 = 前 3 个完整自然日，不含当日")
    void windowShouldExcludeToday() {
        Map<LocalDate, DailyConsume> m = daily("8.50", "6.00", "6.00");
        // 当日消费很高也不影响判定（当日不计入）
        m.put(BIZ, new DailyConsume(SID, BIZ, new BigDecimal("88.00"), 3));
        Optional<WarningCandidate> c = rule.evaluate(SID, BIZ, m);
        assertTrue(c.isPresent());
        assertEquals(3, c.get().getDays().size());
        assertEquals(BIZ.minusDays(3), c.get().getDays().get(0));
        assertEquals(BIZ.minusDays(1), c.get().getDays().get(2));
        assertFalse(c.get().getDays().contains(BIZ), "窗口不得包含当日");
    }

    @Test
    @DisplayName("规则停用 → 不产出候选")
    void shouldNotHitWhenRuleDisabled() {
        LowConsumeRule disabled = new LowConsumeRule(
                new RuleConfig("LOW_CONSUME_3D", "连续3天低消费", 3, new BigDecimal("10.00"), "Asia/Shanghai", false));
        assertFalse(disabled.evaluate(SID, BIZ, daily("1.00", "1.00", "1.00")).isPresent());
    }

    @Test
    @DisplayName("去重键与明细 JSON 与契约一致")
    void dedupKeyAndDetailJson() {
        WarningCandidate c = rule.evaluate(SID, BIZ, daily("8.50", "6.00", "0.00")).orElseThrow();
        assertEquals("warning:dedup:20210001:2026-11-23:LOW_CONSUME_3D", c.dedupKey());
        assertEquals("{\"days\":[\"2026-11-20\",\"2026-11-21\",\"2026-11-22\"],\"amounts\":[\"8.50\",\"6.00\",\"0.00\"]}",
                c.toDetailJson());
    }

    @Test
    @DisplayName("参数可改：days=5 时窗口变为 5 天")
    void configurableDays() {
        LowConsumeRule five = new LowConsumeRule(
                new RuleConfig("LOW_CONSUME_5D", "连续5天低消费", 5, new BigDecimal("15.00"), "Asia/Shanghai", true));
        Optional<WarningCandidate> c = five.evaluate(SID, BIZ, daily("8.50", "6.00", "9.00"));
        assertTrue(c.isPresent());
        assertEquals(5, c.get().getDays().size());
        assertEquals(BIZ.minusDays(5), c.get().getDays().get(0));
    }
}
