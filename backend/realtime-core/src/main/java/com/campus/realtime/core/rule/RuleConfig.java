package com.campus.realtime.core.rule;

import java.math.BigDecimal;
import java.time.ZoneId;

/**
 * 预警规则参数（对应 {@code campus_realtime.warning_rule} 一行，{@code params_json} 解析后）。
 *
 * <p>确认 Q-E 口径固化在此：{@code days=3}、{@code amount=10.00}、{@code timezone=Asia/Shanghai}。
 * 参数可在管理端 {@code PUT /api/admin/realtime/rules} 修改，Flink 作业每 60s 重新拉取生效
 * （docs/API契约.md §5.7）。</p>
 */
public final class RuleConfig {

    public static final String DEFAULT_RULE_CODE = "LOW_CONSUME_3D";
    public static final BigDecimal DEFAULT_THRESHOLD = new BigDecimal("10.00");
    public static final int DEFAULT_DAYS = 3;
    public static final String DEFAULT_TIMEZONE = "Asia/Shanghai";

    private final String ruleCode;
    private final String ruleName;
    private final int days;
    private final BigDecimal amount;
    private final String timezone;
    private final boolean enabled;

    public RuleConfig(String ruleCode, String ruleName, int days, BigDecimal amount, String timezone, boolean enabled) {
        if (days <= 0) {
            throw new IllegalArgumentException("days 必须为正整数");
        }
        if (amount == null) {
            throw new IllegalArgumentException("amount 不能为 null");
        }
        this.ruleCode = ruleCode;
        this.ruleName = ruleName;
        this.days = days;
        this.amount = amount;
        this.timezone = timezone;
        this.enabled = enabled;
    }

    /** 确认 Q-E 的出厂默认规则：连续 3 个完整自然日每日 &lt;10.00 元。 */
    public static RuleConfig defaultLowConsumeRule() {
        return new RuleConfig(DEFAULT_RULE_CODE, "连续3天低消费", DEFAULT_DAYS, DEFAULT_THRESHOLD, DEFAULT_TIMEZONE, true);
    }

    public static ZoneId zone() {
        return ZoneId.of(DEFAULT_TIMEZONE);
    }

    public String getRuleCode() {
        return ruleCode;
    }

    public String getRuleName() {
        return ruleName;
    }

    public int getDays() {
        return days;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getTimezone() {
        return timezone;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** 供前端/日志展示的参数串，与 API 契约 §5.7 的 {@code params} 结构一致。 */
    public String toParamsJson() {
        return "{\"days\":" + days + ",\"amount\":\"" + amount.toPlainString() + "\",\"timezone\":\"" + timezone + "\"}";
    }
}
