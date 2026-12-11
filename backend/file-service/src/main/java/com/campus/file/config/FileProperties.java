package com.campus.file.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 文件服务配置。所有敏感项一律走环境变量，配置文件里不出现真实口令。
 */
@ConfigurationProperties(prefix = "campus.file")
public class FileProperties {

    /** 单文件上限，ADR-14 定为 10MB。 */
    private long maxFileSize = 10L * 1024 * 1024;

    /** 单用户总配额，ADR-14 定为 200MB。 */
    private long userQuota = 200L * 1024 * 1024;

    /** 图片长边上限，超出按比例压缩；0 表示不压缩。 */
    private int imageMaxEdge = 1920;

    /** 缩略图边长。 */
    private int thumbnailSize = 200;

    /** 签名 URL 默认有效期（秒）。 */
    private int urlExpireSeconds = 3600;

    /** 签名 URL 有效期上限（秒），契约 §8.2 定 86400。 */
    private int urlExpireMaxSeconds = 86400;

    /** 允许的扩展名白名单（小写，无点）。 */
    private List<String> allowedExtensions = List.of(
            "jpg", "jpeg", "png", "webp", "pdf", "doc", "docx", "xls", "xlsx");

    /** 防盗链：允许的 Referer 主机列表；为空表示不校验（本地自检）。 */
    private List<String> refererHosts = List.of();

    /** 是否开启 Referer 校验。 */
    private boolean refererCheckEnabled = false;

    /** 水印文字；为空表示不加。 */
    private String watermarkText = "";

    private final Storage storage = new Storage();

    public long getMaxFileSize() {
        return maxFileSize;
    }

    public void setMaxFileSize(long maxFileSize) {
        this.maxFileSize = maxFileSize;
    }

    public long getUserQuota() {
        return userQuota;
    }

    public void setUserQuota(long userQuota) {
        this.userQuota = userQuota;
    }

    public int getImageMaxEdge() {
        return imageMaxEdge;
    }

    public void setImageMaxEdge(int imageMaxEdge) {
        this.imageMaxEdge = imageMaxEdge;
    }

    public int getThumbnailSize() {
        return thumbnailSize;
    }

    public void setThumbnailSize(int thumbnailSize) {
        this.thumbnailSize = thumbnailSize;
    }

    public int getUrlExpireSeconds() {
        return urlExpireSeconds;
    }

    public void setUrlExpireSeconds(int urlExpireSeconds) {
        this.urlExpireSeconds = urlExpireSeconds;
    }

    public int getUrlExpireMaxSeconds() {
        return urlExpireMaxSeconds;
    }

    public void setUrlExpireMaxSeconds(int urlExpireMaxSeconds) {
        this.urlExpireMaxSeconds = urlExpireMaxSeconds;
    }

    public List<String> getAllowedExtensions() {
        return allowedExtensions;
    }

    public void setAllowedExtensions(List<String> allowedExtensions) {
        this.allowedExtensions = allowedExtensions;
    }

    public List<String> getRefererHosts() {
        return refererHosts;
    }

    public void setRefererHosts(List<String> refererHosts) {
        this.refererHosts = refererHosts;
    }

    public boolean isRefererCheckEnabled() {
        return refererCheckEnabled;
    }

    public void setRefererCheckEnabled(boolean refererCheckEnabled) {
        this.refererCheckEnabled = refererCheckEnabled;
    }

    public String getWatermarkText() {
        return watermarkText;
    }

    public void setWatermarkText(String watermarkText) {
        this.watermarkText = watermarkText;
    }

    public Storage getStorage() {
        return storage;
    }

    /** MinIO 连接参数。accessKey/secretKey 只从环境变量读，见 application.yml。 */
    public static class Storage {

        private String endpoint = "http://127.0.0.1:9000";
        private String accessKey = "";
        private String secretKey = "";
        private String bucket = "campus-file";
        private String region = "us-east-1";
        /** 是否启用，false 时降级为本地磁盘存储（无 MinIO 环境自检用）。 */
        private boolean enabled = true;
        /** 本地磁盘降级目录。 */
        private String localDir = "./data/file-store";
        /** 对外可访问的地基地址，用于拼返回给前端的 URL。 */
        private String publicBaseUrl = "";

        public String getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(String endpoint) {
            this.endpoint = endpoint;
        }

        public String getAccessKey() {
            return accessKey;
        }

        public void setAccessKey(String accessKey) {
            this.accessKey = accessKey;
        }

        public String getSecretKey() {
            return secretKey;
        }

        public void setSecretKey(String secretKey) {
            this.secretKey = secretKey;
        }

        public String getBucket() {
            return bucket;
        }

        public void setBucket(String bucket) {
            this.bucket = bucket;
        }

        public String getRegion() {
            return region;
        }

        public void setRegion(String region) {
            this.region = region;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getLocalDir() {
            return localDir;
        }

        public void setLocalDir(String localDir) {
            this.localDir = localDir;
        }

        public String getPublicBaseUrl() {
            return publicBaseUrl;
        }

        public void setPublicBaseUrl(String publicBaseUrl) {
            this.publicBaseUrl = publicBaseUrl;
        }
    }
}
