package com.campus.realtime.controller;

import com.campus.realtime.common.ApiResponse;
import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.core.rule.RuleConfig;
import com.campus.realtime.repository.WarningRuleRepository;
import com.campus.realtime.service.RuleCache;
import com.campus.realtime.service.SceneRuleLabelService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * §5.7 预警规则管理 {@code GET|PUT /api/admin/realtime/rules}。
 *
 * <p>PUT 落库后<b>立即刷新 {@link RuleCache}</b>，Flink 作业每 60s 拉取一次同样生效，
 * 实现「改参数不重启」（API 契约 §5.7 明确要求）。</p>
 */
@RestController
@RequestMapping("/api/admin/realtime")
public class RuleAdminController {

    private final WarningRuleRepository repository;
    private final RuleCache ruleCache;
    private final SceneRuleLabelService sceneRuleLabelService;

    public RuleAdminController(WarningRuleRepository repository, RuleCache ruleCache,
                               SceneRuleLabelService sceneRuleLabelService) {
        this.repository = repository;
        this.ruleCache = ruleCache;
        this.sceneRuleLabelService = sceneRuleLabelService;
    }

    @GetMapping("/rules")
    public ApiResponse<List<Map<String, Object>>> list() {
        List<Map<String, Object>> data = new ArrayList<>();
        ruleCache.all().values().forEach(c -> data.add(toView(c)));
        return ApiResponse.ok(data);
    }

    @PutMapping("/rules")
    public ApiResponse<List<Map<String, Object>>> update(@RequestBody List<Map<String, Object>> body) {
        if (body == null || body.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "rules 不能为空");
        }
        for (Map<String, Object> item : body) {
            String code = String.valueOf(item.getOrDefault("ruleCode", RuleConfig.DEFAULT_RULE_CODE));
            @SuppressWarnings("unchecked")
            Map<String, Object> params = item.get("params") instanceof Map ? (Map<String, Object>) item.get("params") : Map.of();
            int days = toInt(params.getOrDefault("days", RuleConfig.DEFAULT_DAYS));
            BigDecimal amount = new BigDecimal(String.valueOf(params.getOrDefault("amount", RuleConfig.DEFAULT_THRESHOLD)));
            String tz = String.valueOf(params.getOrDefault("timezone", RuleConfig.DEFAULT_TIMEZONE));
            boolean enabled = Boolean.parseBoolean(String.valueOf(item.getOrDefault("enabled", true)));
            if (days <= 0 || days > 30) {
                throw new BizException(ErrorCode.PARAM_INVALID, "days 取值范围 1–30");
            }
            if (amount.signum() < 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "amount 不能为负");
            }
            RuleConfig cfg = new RuleConfig(code, String.valueOf(item.getOrDefault("ruleName", code)),
                    days, amount, tz, enabled);
            repository.update(cfg);
            ruleCache.put(cfg);
        }
        List<Map<String, Object>> data = new ArrayList<>();
        ruleCache.all().values().forEach(c -> data.add(toView(c)));
        return ApiResponse.ok(data);
    }

    /**
     * 规则视图。
     *
     * <p>{@code ruleName} 优先取场景配置的 {@code label}：同一套规则在九个服务里
     * 叫同一个名字，改文案不用逐个服务发版。场景配置取不到时回退数据库的 {@code rule_name}，
     * 并用 {@code labelSource} 标明这次用的是哪个来源——静默回退会让「配置没接上」
     * 看起来和「配置就是这样」完全一样。
     */
    private Map<String, Object> toView(RuleConfig c) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("days", c.getDays());
        params.put("amount", c.getAmount().toPlainString());
        params.put("timezone", c.getTimezone());
        SceneRuleLabelService.RuleLabel label =
                sceneRuleLabelService.label(c.getRuleCode(), c.getRuleName());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ruleCode", c.getRuleCode());
        m.put("ruleName", label.name());
        m.put("labelSource", label.source());
        m.put("enabled", c.isEnabled());
        m.put("params", params);
        if (label.severity() != null) {
            m.put("severity", label.severity());
        }
        if (label.degraded()) {
            // 降级要说出来：否则调用方以为看到的是当前场景口径。
            // sceneStale 区分「从没取到过」与「取到过但这次刷新失败、用的是旧值」——
            // 前者说明配置没接上，后者说明图服务此刻不通，处置动作不同。
            m.put("sceneDegraded", true);
            m.put("sceneStale", label.stale());
            m.put("sceneDegradeReason", label.degradeReason());
        }
        return m;
    }

    private static int toInt(Object v) {
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "days 必须为整数");
        }
    }
}
