package com.campus.realtime.service;

import com.campus.realtime.core.rule.RuleConfig;
import com.campus.realtime.repository.WarningRuleRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 预警规则本地缓存（API 契约 §5.7：「参数变更落 MySQL warning_rule，Flink 作业每 60s 拉取生效」）。
 *
 * <p>本类是这个契约在服务侧的落点：{@link #refresh()} 定时（默认 60s）从库重载，
 * 管理端 PUT 之后立即调用一次，保证「不重启即生效」。</p>
 */
@Service
public class RuleCache {

    private static final Logger log = LoggerFactory.getLogger(RuleCache.class);

    private final WarningRuleRepository repository;
    private final Map<String, RuleConfig> cache = new ConcurrentHashMap<>();

    public RuleCache(WarningRuleRepository repository) {
        this.repository = repository;
    }

    @PostConstruct
    public void init() {
        refresh();
    }

    /** 每 60s 刷新（可由 campus.realtime.rule-refresh-seconds 调整）。 */
    @Scheduled(fixedDelayString = "${campus.realtime.rule-refresh-seconds:60}000")
    public void refresh() {
        try {
            var list = repository.findAll();
            if (list.isEmpty()) {
                cache.putIfAbsent(RuleConfig.DEFAULT_RULE_CODE, RuleConfig.defaultLowConsumeRule());
                return;
            }
            for (RuleConfig c : list) {
                cache.put(c.getRuleCode(), c);
            }
            log.debug("预警规则已刷新，共 {} 条", cache.size());
        } catch (Exception e) {
            log.warn("预警规则刷新失败，沿用上次缓存: {}", e.getMessage());
            cache.putIfAbsent(RuleConfig.DEFAULT_RULE_CODE, RuleConfig.defaultLowConsumeRule());
        }
    }

    public RuleConfig lowConsumeRule() {
        return cache.getOrDefault(RuleConfig.DEFAULT_RULE_CODE, RuleConfig.defaultLowConsumeRule());
    }

    public void put(RuleConfig cfg) {
        cache.put(cfg.getRuleCode(), cfg);
    }

    public Map<String, RuleConfig> all() {
        return Map.copyOf(cache);
    }
}
