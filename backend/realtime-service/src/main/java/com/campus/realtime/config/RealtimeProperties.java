package com.campus.realtime.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 业务开关配置（application.yml 的 {@code campus.realtime.*}）。
 *
 * <p>lite 档默认 {@code kafka.enabled=false}：容器内没有 Kafka 时服务仍可启动并对外提供
 * REST 接口（预警列表/排行/入馆），由 {@code /api/realtime/dev/simulate} 触发模拟判定，
 * 保证现场演示即使中间件缺失也能演示核心口径。</p>
 */
@ConfigurationProperties(prefix = "campus.realtime")
public class RealtimeProperties {

    private boolean kafkaEnabled = false;
    private String consumeTopic = "campus.cdc.consume";
    private String borrowTopic = "campus.cdc.borrow";
    private String behaviorTopic = "campus.behavior.log";
    private String warningTopic = "campus.warning.event";
    private String wsPushTopic = "campus.ws.push";
    private long ruleRefreshSeconds = 60;
    private String dataScope = "ALL";

    /**
     * 内部接口令牌（{@code X-Internal-Token} 的期望值），只从环境变量 {@code GRAPH_INTERNAL_TOKEN} 注入。
     *
     * <p>默认空串而不是写一个可用字面量：留默认值等于把令牌提交进仓库，且会让人误以为
     * "不配也能用"。空串的语义是"没配置就一律拒绝"，与 graph-service 的
     * {@code graph.sync.internal-token} 同一口径、同一环境变量，部署时只需配一处。
     */
    private String internalToken = "";

    public boolean isKafkaEnabled() {
        return kafkaEnabled;
    }

    public void setKafkaEnabled(boolean kafkaEnabled) {
        this.kafkaEnabled = kafkaEnabled;
    }

    public String getConsumeTopic() {
        return consumeTopic;
    }

    public void setConsumeTopic(String consumeTopic) {
        this.consumeTopic = consumeTopic;
    }

    public String getBorrowTopic() {
        return borrowTopic;
    }

    public void setBorrowTopic(String borrowTopic) {
        this.borrowTopic = borrowTopic;
    }

    public String getBehaviorTopic() {
        return behaviorTopic;
    }

    public void setBehaviorTopic(String behaviorTopic) {
        this.behaviorTopic = behaviorTopic;
    }

    public String getWarningTopic() {
        return warningTopic;
    }

    public void setWarningTopic(String warningTopic) {
        this.warningTopic = warningTopic;
    }

    public String getWsPushTopic() {
        return wsPushTopic;
    }

    public void setWsPushTopic(String wsPushTopic) {
        this.wsPushTopic = wsPushTopic;
    }

    public long getRuleRefreshSeconds() {
        return ruleRefreshSeconds;
    }

    public void setRuleRefreshSeconds(long ruleRefreshSeconds) {
        this.ruleRefreshSeconds = ruleRefreshSeconds;
    }

    public String getDataScope() {
        return dataScope;
    }

    public void setDataScope(String dataScope) {
        this.dataScope = dataScope;
    }

    public String getInternalToken() {
        return internalToken;
    }

    public void setInternalToken(String internalToken) {
        this.internalToken = internalToken == null ? "" : internalToken;
    }
}
