package com.campus.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Sentinel 限流熔断规则（Nacos 配置 {@code campus.gateway.sentinel}，可热更新；架构设计 §10.3）。
 */
@ConfigurationProperties(prefix = "campus.gateway.sentinel")
public class SentinelRulesProperties {

    private boolean enabled = true;

    /** 流控规则（按路径 API 名）。 */
    private List<FlowRule> flows = new ArrayList<>(List.of(
            new FlowRule("login", "/api/auth/login", 10.0),
            new FlowRule("ai", "/api/ai/**", 5.0),
            new FlowRule("users", "/api/users/**", 50.0),
            new FlowRule("data", "/api/data/**", 20.0),
            new FlowRule("analytics", "/api/analytics/**", 10.0)
    ));

    /** 熔断规则（按路由 id）。 */
    private List<DegradeRule> degrades = new ArrayList<>(List.of(
            new DegradeRule("auth-service", 0.5, 10),
            new DegradeRule("ai-service", 0.5, 10),
            new DegradeRule("data-service", 0.5, 10)
    ));

    public static class FlowRule {
        private String name;
        private String path;
        private double qps = 20.0;

        public FlowRule() {
        }

        public FlowRule(String name, String path, double qps) {
            this.name = name;
            this.path = path;
            this.qps = qps;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }

        public double getQps() {
            return qps;
        }

        public void setQps(double qps) {
            this.qps = qps;
        }
    }

    public static class DegradeRule {
        private String resource;
        /** 慢调用比例阈值。 */
        private double slowRatioThreshold = 0.5;
        /** 熔断时长（秒）。 */
        private int timeWindow = 10;

        public DegradeRule() {
        }

        public DegradeRule(String resource, double slowRatioThreshold, int timeWindow) {
            this.resource = resource;
            this.slowRatioThreshold = slowRatioThreshold;
            this.timeWindow = timeWindow;
        }

        public String getResource() {
            return resource;
        }

        public void setResource(String resource) {
            this.resource = resource;
        }

        public double getSlowRatioThreshold() {
            return slowRatioThreshold;
        }

        public void setSlowRatioThreshold(double slowRatioThreshold) {
            this.slowRatioThreshold = slowRatioThreshold;
        }

        public int getTimeWindow() {
            return timeWindow;
        }

        public void setTimeWindow(int timeWindow) {
            this.timeWindow = timeWindow;
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<FlowRule> getFlows() {
        return flows;
    }

    public void setFlows(List<FlowRule> flows) {
        this.flows = flows;
    }

    public List<DegradeRule> getDegrades() {
        return degrades;
    }

    public void setDegrades(List<DegradeRule> degrades) {
        this.degrades = degrades;
    }
}
