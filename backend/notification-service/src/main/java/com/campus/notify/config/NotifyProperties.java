package com.campus.notify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 通知服务可调参数。默认值对齐 docs/API契约.md §7 与 docs/架构设计.md §8.2。
 */
@ConfigurationProperties(prefix = "notify")
public class NotifyProperties {

    private final Ws ws = new Ws();
    private final Jwt jwt = new Jwt();
    private final Send send = new Send();
    private final Unread unread = new Unread();

    public Ws getWs() {
        return ws;
    }

    public Jwt getJwt() {
        return jwt;
    }

    public Send getSend() {
        return send;
    }

    public Unread getUnread() {
        return unread;
    }

    public static class Ws {
        /** 连接上限 200：契约写死，超限拒绝而不是排队，避免连接堆积拖垮内存 */
        private int maxConnections = 200;
        /** 心跳超时 60s，契约要求 25s 发一次 PING */
        private long heartbeatTimeoutMs = 60_000L;
        /** 超时检测周期 */
        private long reaperIntervalMs = 10_000L;
        /** 单帧文本上限，防止恶意大帧 */
        private int maxTextMessageBytes = 8192;
        /**
         * 允许的 Origin。刻意不用 "*"：任意网页都能借用户 token 建连读取推送内容。
         *
         * <p>默认<b>空清单</b>：写死本机地址在单机演示时看着能跑，换到局域网、虚拟机或域名部署
         * 就变成"页面打得开、实时通知连不上"，而且排查时看不出问题在配置里。
         * 真实来源由环境变量 {@code NOTIFY_WS_ALLOWED_ORIGINS}（逗号分隔）注入，
         * 缺失时握手一律拒绝并在日志里点名该变量。
         */
        private java.util.List<String> allowedOrigins = new java.util.ArrayList<>();

        public java.util.List<String> getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(java.util.List<String> allowedOrigins) {
            this.allowedOrigins = allowedOrigins == null
                    ? new java.util.ArrayList<>() : allowedOrigins;
        }

        public int getMaxConnections() {
            return maxConnections;
        }

        public void setMaxConnections(int maxConnections) {
            this.maxConnections = maxConnections;
        }

        public long getHeartbeatTimeoutMs() {
            return heartbeatTimeoutMs;
        }

        public void setHeartbeatTimeoutMs(long heartbeatTimeoutMs) {
            this.heartbeatTimeoutMs = heartbeatTimeoutMs;
        }

        public long getReaperIntervalMs() {
            return reaperIntervalMs;
        }

        public void setReaperIntervalMs(long reaperIntervalMs) {
            this.reaperIntervalMs = reaperIntervalMs;
        }

        public int getMaxTextMessageBytes() {
            return maxTextMessageBytes;
        }

        public void setMaxTextMessageBytes(int maxTextMessageBytes) {
            this.maxTextMessageBytes = maxTextMessageBytes;
        }
    }

    public static class Jwt {
        /**
         * HS256 密钥，必须由环境变量注入。
         * 刻意不给默认值：给了默认值就等于把签名密钥写进代码，任何拿到仓库的人都能伪造 token。
         */
        private String secret;
        /** 与 auth-service 签发的 issuer 对齐 */
        private String issuer = "campus-auth";

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public String getIssuer() {
            return issuer;
        }

        public void setIssuer(String issuer) {
            this.issuer = issuer;
        }
    }

    public static class Send {
        /** 内部服务调用令牌，与网关约定一致 */
        private String internalToken;
        /** 邮件渠道开关；lite 档无 SMTP，默认关闭并记 SKIPPED */
        private boolean emailEnabled = false;

        public String getInternalToken() {
            return internalToken;
        }

        public void setInternalToken(String internalToken) {
            this.internalToken = internalToken;
        }

        public boolean isEmailEnabled() {
            return emailEnabled;
        }

        public void setEmailEnabled(boolean emailEnabled) {
            this.emailEnabled = emailEnabled;
        }
    }

    public static class Unread {
        /** Redis Hash key 前缀，契约 §7.3 指定 notify:unread:{userId} */
        private String keyPrefix = "notify:unread:";
        /** 热缓存过期时间；过期后从 user_unread 回填，不是丢数据 */
        private long cacheTtlSeconds = 7 * 24 * 3600L;

        public String getKeyPrefix() {
            return keyPrefix;
        }

        public void setKeyPrefix(String keyPrefix) {
            this.keyPrefix = keyPrefix;
        }

        public long getCacheTtlSeconds() {
            return cacheTtlSeconds;
        }

        public void setCacheTtlSeconds(long cacheTtlSeconds) {
            this.cacheTtlSeconds = cacheTtlSeconds;
        }
    }
}
