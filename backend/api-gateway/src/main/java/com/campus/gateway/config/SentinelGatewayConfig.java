package com.campus.gateway.config;

import com.alibaba.csp.sentinel.adapter.gateway.common.SentinelGatewayConstants;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiDefinition;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiPathPredicateItem;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiPredicateItem;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.GatewayApiDefinitionManager;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import com.alibaba.csp.sentinel.adapter.gateway.sc.SentinelGatewayFilter;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.BlockRequestHandler;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.GatewayCallbackManager;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRule;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager;
import com.alibaba.csp.sentinel.slots.block.degrade.circuitbreaker.CircuitBreakerStrategy;
import com.campus.common.api.ErrorCode;
import com.campus.common.api.R;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.HashSet;
import java.util.Set;

/**
 * Sentinel 网关限流与熔断（架构设计 §10.3、错误码 50002/50003）。
 *
 * <p>规则来源：Nacos {@code campus.gateway.sentinel}，默认 5 条流控 + 3 条熔断。
 * 限流按路径统计：登录 10 QPS、AI 5 QPS、用户 50 QPS、数据 20 QPS、分析 10 QPS。
 */
@Configuration
public class SentinelGatewayConfig {

    private static final Logger log = LoggerFactory.getLogger(SentinelGatewayConfig.class);

    private final SentinelRulesProperties properties;

    public SentinelGatewayConfig(SentinelRulesProperties properties) {
        this.properties = properties;
    }

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public GlobalFilter sentinelGatewayFilter() {
        return new SentinelGatewayFilter();
    }

    @PostConstruct
    public void initRules() {
        if (!properties.isEnabled()) {
            log.warn("Sentinel 网关规则已关闭（campus.gateway.sentinel.enabled=false）");
            return;
        }
        GatewayCallbackManager.setBlockHandler(blockHandler());

        Set<ApiDefinition> definitions = new HashSet<>();
        Set<GatewayFlowRule> gatewayRules = new HashSet<>();
        for (SentinelRulesProperties.FlowRule flow : properties.getFlows()) {
            ApiPredicateItem item = new ApiPathPredicateItem()
                    .setPattern(flow.getPath())
                    .setMatchStrategy(SentinelGatewayConstants.URL_MATCH_STRATEGY_PREFIX);
            definitions.add(new ApiDefinition(flow.getName()).setPredicateItems(new HashSet<>(Set.of(item))));
            gatewayRules.add(new GatewayFlowRule(flow.getName())
                    .setResourceMode(SentinelGatewayConstants.RESOURCE_MODE_CUSTOM_API_NAME)
                    .setCount(flow.getQps())
                    .setIntervalSec(1));
        }
        GatewayApiDefinitionManager.loadApiDefinitions(definitions);
        GatewayRuleManager.loadRules(gatewayRules);

        java.util.List<DegradeRule> degradeRules = new java.util.ArrayList<>();
        for (SentinelRulesProperties.DegradeRule degrade : properties.getDegrades()) {
            DegradeRule rule = new DegradeRule(degrade.getResource())
                    .setGrade(CircuitBreakerStrategy.SLOW_REQUEST_RATIO.getType())
                    .setCount(degrade.getSlowRatioThreshold())
                    .setSlowRatioThreshold(degrade.getSlowRatioThreshold())
                    .setMinRequestAmount(10)
                    .setStatIntervalMs(10_000)
                    .setTimeWindow(degrade.getTimeWindow());
            degradeRules.add(rule);
        }
        DegradeRuleManager.loadRules(degradeRules);
        log.info("Sentinel 已加载 {} 条流控规则、{} 条熔断规则", gatewayRules.size(), degradeRules.size());
    }

    /** 限流/熔断统一响应：契约错误码 50002 / 50003，HTTP 429。 */
    private static BlockRequestHandler blockHandler() {
        return (ServerWebExchange exchange, Throwable ex) -> {
            ErrorCode code = isFlowLimit(ex) ? ErrorCode.RATE_LIMITED : ErrorCode.CIRCUIT_OPEN;
            R<Void> body = R.fail(code);
            return ServerResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Mono.just(body));
        };
    }

    private static boolean isFlowLimit(Throwable ex) {
        return ex instanceof com.alibaba.csp.sentinel.slots.block.flow.FlowException
                || ex instanceof com.alibaba.csp.sentinel.slots.block.flow.param.ParamFlowException
                || ex instanceof com.alibaba.csp.sentinel.slots.block.authority.AuthorityException
                || (ex != null && ex.getMessage() != null && ex.getMessage().contains("Flow"));
    }
}
