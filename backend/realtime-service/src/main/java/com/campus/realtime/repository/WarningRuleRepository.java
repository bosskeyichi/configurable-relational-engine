package com.campus.realtime.repository;

import com.campus.realtime.core.rule.RuleConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;

/**
 * 预警规则仓储（{@code campus_realtime.warning_rule}，db §6.1）。
 *
 * <p>管理端 {@code PUT /api/admin/realtime/rules} 改库，{@link com.campus.realtime.service.RuleCache}
 * 每 60s 刷新一次，实现「参数变更不重启生效」（API 契约 §5.7）。</p>
 *
 * <p>{@code params_json} 用 Jackson 解析而非正则 —— 避免转义错误，且字段缺失时有明确默认值。</p>
 */
@Repository
public class WarningRuleRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = new ObjectMapper();

    public WarningRuleRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<RuleConfig> findAll() {
        return jdbc.query("SELECT rule_code, rule_name, enabled, params_json, level FROM warning_rule ORDER BY rule_code",
                (rs, i) -> {
                    String params = rs.getString("params_json");
                    int days = RuleConfig.DEFAULT_DAYS;
                    BigDecimal amount = RuleConfig.DEFAULT_THRESHOLD;
                    String tz = RuleConfig.DEFAULT_TIMEZONE;
                    if (params != null && !params.isBlank()) {
                        try {
                            JsonNode node = mapper.readTree(params);
                            days = node.path("days").asInt(days);
                            String amt = node.path("amount").asText(null);
                            if (amt != null && !amt.isBlank()) {
                                amount = new BigDecimal(amt);
                            }
                            String zone = node.path("timezone").asText(null);
                            if (zone != null && !zone.isBlank()) {
                                tz = zone;
                            }
                        } catch (Exception ignore) {
                            // 参数解析失败时沿用确认 Q-E 的出厂默认值，保证判定口径不漂移
                        }
                    }
                    return new RuleConfig(rs.getString("rule_code"), rs.getString("rule_name"), days, amount, tz,
                            rs.getInt("enabled") == 1);
                });
    }

    public void update(RuleConfig cfg) {
        jdbc.update("UPDATE warning_rule SET enabled=?, params_json=?, updated_at=CURRENT_TIMESTAMP WHERE rule_code=?",
                cfg.isEnabled() ? 1 : 0, cfg.toParamsJson(), cfg.getRuleCode());
    }
}
