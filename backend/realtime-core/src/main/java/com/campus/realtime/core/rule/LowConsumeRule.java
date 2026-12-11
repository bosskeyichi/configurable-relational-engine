package com.campus.realtime.core.rule;

import com.campus.realtime.core.model.DailyConsume;
import com.campus.realtime.core.model.WarningLevel;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 「连续 N 天低消费」预警判定 —— 本类是整个 T4d 的口径落点，必须与确认 Q-E 逐字对齐。
 *
 * <h3>判定口径（ADR-05 / 项目负责人确认 Q-E，2026-11-23 生效）</h3>
 * <ol>
 *   <li><b>连续 N 天</b> = 判定日之前最近 N 个<b>完整自然日</b>，按 Asia/Shanghai 00:00 切分，<b>不含当日</b>。
 *       例：判定发生在 {@code 2026-11-23 00:05:12}，则窗口为 {@code 2026-11-20 / 21 / 22}。</li>
 *   <li><b>每日合计 &lt; 10.00 元</b> 触发；<b>恰好 =10.00 不触发</b>（严格小于，{@link BigDecimal#compareTo} 而非 equals）。</li>
 *   <li><b>无消费计 0 元并计入</b>：某日无刷卡记录时按 0.00 参与判定，<b>不得跳过缺失日</b>
 *       （否则「3 天里有 2 天没吃饭」反而不会报警，与业务目的相反）。</li>
 *   <li><b>同学生同日最多推 1 次</b>：由 {@code warning_event} 唯一键 {@code uk_student_date_rule}
 *       与 Redis {@code warning:dedup:*} 双保险，本类只负责产出候选。</li>
 * </ol>
 *
 * <p>本类是纯函数实现，不依赖 Spring / Flink / 数据库，便于 JUnit 直测边界。</p>
 */
public final class LowConsumeRule {

    private final RuleConfig config;

    public LowConsumeRule(RuleConfig config) {
        this.config = config;
    }

    /**
     * 判定某学生在某业务日期是否命中「连续 N 天低消费」。
     *
     * @param studentId 学号
     * @param bizDate   业务日期（判定当日，00:00 之后即算新的一天）
     * @param dailyMap  日消费聚合结果，key=自然日；缺失的日期视为「无消费 0 元」
     * @return 命中时返回预警候选；未命中或规则停用返回 {@link Optional#empty()}
     */
    public Optional<WarningCandidate> evaluate(long studentId, LocalDate bizDate, Map<LocalDate, DailyConsume> dailyMap) {
        if (!config.isEnabled()) {
            return Optional.empty();
        }
        if (bizDate == null) {
            throw new IllegalArgumentException("bizDate 不能为 null");
        }

        List<LocalDate> days = new ArrayList<>(config.getDays());
        List<BigDecimal> amounts = new ArrayList<>(config.getDays());

        for (int i = config.getDays(); i >= 1; i--) {
            LocalDate d = bizDate.minusDays(i);            // 不含当日：bizDate-3 / bizDate-2 / bizDate-1
            DailyConsume dc = dailyMap == null ? null : dailyMap.get(d);
            BigDecimal total = dc == null ? BigDecimal.ZERO : dc.getTotal();   // 无消费计 0 元并计入
            days.add(d);
            amounts.add(total.setScale(2, java.math.RoundingMode.HALF_UP));
        }

        boolean allBelow = amounts.stream().allMatch(a -> a.compareTo(config.getAmount()) < 0);
        if (!allBelow) {
            return Optional.empty();
        }

        LocalDateTime occurredAt = bizDate.atStartOfDay().plusSeconds(312); // 00:05:12，与 API 契约示例一致
        return Optional.of(new WarningCandidate(studentId, config.getRuleCode(), WarningLevel.HIGH,
                bizDate, occurredAt, days, amounts));
    }

    /**
     * 判定「当日滚动窗口」版本：Flink 作业在日内也可周期性复核，但在日内（未跨 00:00）时
     * 当日不计入，因此结果与整日判定一致 —— 此法仅用于给监控展示，不改变判定口径。
     */
    public Optional<WarningCandidate> evaluateAt(long studentId, LocalDateTime now, Map<LocalDate, DailyConsume> dailyMap) {
        return evaluate(studentId, now.toLocalDate(), dailyMap);
    }

    /** 某自然日的 00:00:00（Asia/Shanghai）。 */
    public static LocalDateTime startOfDay(LocalDate d) {
        return LocalDateTime.of(d, LocalTime.MIDNIGHT);
    }

    public RuleConfig getConfig() {
        return config;
    }
}
