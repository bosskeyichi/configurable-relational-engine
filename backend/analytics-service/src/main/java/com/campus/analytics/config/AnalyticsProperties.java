package com.campus.analytics.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 服务级配置。上游地址全部走配置，不在代码里写死 IP 或端口，
 * 这样 full/lite 两档切换只改 yml，不改代码（架构 §8）。
 */
@ConfigurationProperties(prefix = "campus.analytics")
public class AnalyticsProperties {

    /** 上游基础地址：容器内用服务名，本机联调用 localhost。 */
    private String userBaseUrl = "http://user-service:8082";
    private String graphBaseUrl = "http://graph-service:8084";
    private String realtimeBaseUrl = "http://realtime-service:8085";

    /** 单次上游调用超时（毫秒）。大屏 P95 ≤2s，三路并行后留足单路预算。 */
    private int upstreamTimeoutMs = 1200;

    /** 大屏缓存秒数，与契约「Redis 缓存 60s」一致；无 Redis 时退化为进程内缓存。 */
    private int screenCacheSeconds = 60;

    /** 上游不可用时是否返回占位数据（lite 演示档），生产建议关掉以便暴露问题。 */
    private boolean fallbackOnError = true;

    /** 单用户并发导出上限（契约 40009 的阈值）。 */
    private int maxConcurrentExportsPerUser = 2;

    /** 同步导出行数上限，超过强制转异步（ADR-04）。 */
    private long syncRowLimit = 50000;

    /** 导出目录；为空则用系统临时目录。 */
    private String exportDir = "";

    public String getUserBaseUrl() {
        return userBaseUrl;
    }

    public void setUserBaseUrl(String userBaseUrl) {
        this.userBaseUrl = userBaseUrl;
    }

    public String getGraphBaseUrl() {
        return graphBaseUrl;
    }

    public void setGraphBaseUrl(String graphBaseUrl) {
        this.graphBaseUrl = graphBaseUrl;
    }

    public String getRealtimeBaseUrl() {
        return realtimeBaseUrl;
    }

    public void setRealtimeBaseUrl(String realtimeBaseUrl) {
        this.realtimeBaseUrl = realtimeBaseUrl;
    }

    public int getUpstreamTimeoutMs() {
        return upstreamTimeoutMs;
    }

    public void setUpstreamTimeoutMs(int upstreamTimeoutMs) {
        this.upstreamTimeoutMs = upstreamTimeoutMs;
    }

    public int getScreenCacheSeconds() {
        return screenCacheSeconds;
    }

    public void setScreenCacheSeconds(int screenCacheSeconds) {
        this.screenCacheSeconds = screenCacheSeconds;
    }

    public boolean isFallbackOnError() {
        return fallbackOnError;
    }

    public void setFallbackOnError(boolean fallbackOnError) {
        this.fallbackOnError = fallbackOnError;
    }

    public int getMaxConcurrentExportsPerUser() {
        return maxConcurrentExportsPerUser;
    }

    public void setMaxConcurrentExportsPerUser(int maxConcurrentExportsPerUser) {
        this.maxConcurrentExportsPerUser = maxConcurrentExportsPerUser;
    }

    public long getSyncRowLimit() {
        return syncRowLimit;
    }

    public void setSyncRowLimit(long syncRowLimit) {
        this.syncRowLimit = syncRowLimit;
    }

    public String getExportDir() {
        return exportDir;
    }

    public void setExportDir(String exportDir) {
        this.exportDir = exportDir;
    }
}
