package com.campus.ai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * AI 服务配置（application.yml 的 {@code campus.ai.*}）。
 *
 * <p>ADR-03 全部可调项集中在此：主/备模型、超时 30s、并发闸门 2、排队上限 10、健康检查 60s、
 * <b>禁止外部 API</b>（只有 {@code baseUrl} 指向本地 Ollama，无任何公网地址）。</p>
 */
@ConfigurationProperties(prefix = "campus.ai")
public class AiProperties {

    /** Ollama 本地地址（默认容器内 ollama:11434；本机演示 127.0.0.1:11434）。禁止填公网地址。 */
    private String baseUrl = "http://127.0.0.1:11434";
    /**
     * 主模型（ADR-03）。默认取本机 {@code ollama list} 实测存在的裸名 {@code qwen2.5:7b}；
     * 文档里的 {@code qwen2.5:7b-instruct-q4_K_M} 是量化标签规范写法，本机未注册该 tag，
     * 直接用会 404 → 60001。需要时用环境变量 {@code AI_PRIMARY} 覆盖，无需改代码。
     */
    private String primaryModel = "qwen2.5:7b";
    /**
     * 备模型（ADR-03：失败/超时自动降级）。本机用 {@code qwen3:4b} 顶替不存在的 3B 量化 tag，
     * 降级链（主失败 → 备 → 60003）保持不变。
     */
    private String fallbackModel = "qwen3:4b";
    /** 单次推理超时（秒），ADR-03 规定 30s。 */
    private int timeoutSeconds = 30;
    /** 并发闸门（8G 显存安全并发 2）。 */
    private int concurrencyLimit = 2;
    /** 排队上限，超限返回 60001。 */
    private int queueLimit = 10;
    /** 健康检查间隔（秒）。 */
    private int healthCheckSeconds = 60;
    /** 是否允许降级到备模型（lite 档可直接锁定 3B）。 */
    private boolean fallbackEnabled = true;
    /** NL2SQL 执行超时（毫秒），ADR-10 规定 10000ms。 */
    private int sqlTimeoutMs = 10000;
    /** NL2SQL 行数硬上限，ADR-10 规定 1000 行。 */
    private int sqlMaxRows = 1000;
    /** NL2SQL 默认返回行数（API 契约 §6.1 默认 200）。 */
    private int sqlDefaultRows = 200;
    /** 只读视图白名单（docs/架构设计.md §7.3，共 8 个）。 */
    private List<String> sqlWhitelistViews = new ArrayList<>();
    /** 内容审核静态敏感词（ADR-13 STATIC_WORDS）。 */
    private List<String> sensitiveWords = new ArrayList<>();

    /**
     * graph-service 基地址，用于拉场景词汇表（{@code GET /api/graph/scene/model}）。
     *
     * <p>留空表示本档不接图服务：此时词汇表回落内置基线并在响应里标 {@code degraded}，
     * 不抛异常也不重试——提示词少一段术语，比整个 AI 能力不可用轻得多。
     *
     * <p>为什么不让它跟着 Nacos 走：这是"另一个服务的地址"，属于部署拓扑，
     * 不是业务参数。放配置中心会让一次推送把 AI 服务指向错误的图实例。
     */
    private String graphBaseUrl = "";

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getPrimaryModel() {
        return primaryModel;
    }

    public void setPrimaryModel(String primaryModel) {
        this.primaryModel = primaryModel;
    }

    public String getFallbackModel() {
        return fallbackModel;
    }

    public void setFallbackModel(String fallbackModel) {
        this.fallbackModel = fallbackModel;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public int getConcurrencyLimit() {
        return concurrencyLimit;
    }

    public void setConcurrencyLimit(int concurrencyLimit) {
        this.concurrencyLimit = concurrencyLimit;
    }

    public int getQueueLimit() {
        return queueLimit;
    }

    public void setQueueLimit(int queueLimit) {
        this.queueLimit = queueLimit;
    }

    public int getHealthCheckSeconds() {
        return healthCheckSeconds;
    }

    public void setHealthCheckSeconds(int healthCheckSeconds) {
        this.healthCheckSeconds = healthCheckSeconds;
    }

    public boolean isFallbackEnabled() {
        return fallbackEnabled;
    }

    public void setFallbackEnabled(boolean fallbackEnabled) {
        this.fallbackEnabled = fallbackEnabled;
    }

    public int getSqlTimeoutMs() {
        return sqlTimeoutMs;
    }

    public void setSqlTimeoutMs(int sqlTimeoutMs) {
        this.sqlTimeoutMs = sqlTimeoutMs;
    }

    public int getSqlMaxRows() {
        return sqlMaxRows;
    }

    public void setSqlMaxRows(int sqlMaxRows) {
        this.sqlMaxRows = sqlMaxRows;
    }

    public int getSqlDefaultRows() {
        return sqlDefaultRows;
    }

    public void setSqlDefaultRows(int sqlDefaultRows) {
        this.sqlDefaultRows = sqlDefaultRows;
    }

    public List<String> getSqlWhitelistViews() {
        return sqlWhitelistViews;
    }

    public void setSqlWhitelistViews(List<String> sqlWhitelistViews) {
        this.sqlWhitelistViews = sqlWhitelistViews;
    }

    public List<String> getSensitiveWords() {
        return sensitiveWords;
    }

    public void setSensitiveWords(List<String> sensitiveWords) {
        this.sensitiveWords = sensitiveWords;
    }

    public String getGraphBaseUrl() {
        return graphBaseUrl;
    }

    public void setGraphBaseUrl(String graphBaseUrl) {
        this.graphBaseUrl = graphBaseUrl == null ? "" : graphBaseUrl;
    }
}
