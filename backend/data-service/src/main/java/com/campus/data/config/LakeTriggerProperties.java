package com.campus.data.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 湖仓作业触发配置（application.yml 的 campus.lake.trigger.*）。
 *
 * <p>commands 是「作业名 → 命令行」映射；用 @ConfigurationProperties 绑定而不是 SpEL
 * `#{...}`，因为 SpEL 对含冒号/空格的命令串会被当成表达式求值，绑定会失败。
 */
@Component
@ConfigurationProperties(prefix = "campus.lake.trigger")
public class LakeTriggerProperties {

    /** false 时 trigger 接口直接返回 503，避免没有 Spark/Flink 的机器上假装成功。 */
    private boolean enabled = false;

    /** 作业名 → 命令行模板；占位符 {bizDate} 由请求日期替换。 */
    private Map<String, String> commands = new LinkedHashMap<>();

    /** 进程输出日志目录。 */
    private String logDir = "logs/lake-jobs";

    /** 单次作业超时分钟数，超时强制终止并标 FAILED。 */
    private long timeoutMinutes = 120;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Map<String, String> getCommands() { return commands; }
    public void setCommands(Map<String, String> commands) { this.commands = commands == null ? new LinkedHashMap<>() : commands; }
    public String getLogDir() { return logDir; }
    public void setLogDir(String logDir) { this.logDir = logDir; }
    public long getTimeoutMinutes() { return timeoutMinutes; }
    public void setTimeoutMinutes(long timeoutMinutes) { this.timeoutMinutes = timeoutMinutes; }
}
