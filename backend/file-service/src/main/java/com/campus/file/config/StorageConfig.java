package com.campus.file.config;

import com.campus.file.storage.LocalStorageClient;
import com.campus.file.storage.MinioStorageClient;
import com.campus.file.storage.StorageClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 存储实现装配。
 *
 * <p>{@code campus.file.storage.enabled=true} 用 MinIO；false 走本地磁盘（自检环境无 MinIO 时）。
 * 两者实现的契约相同，切换只改配置不改代码。
 */
@Configuration
public class StorageConfig {

    private static final Logger log = LoggerFactory.getLogger(StorageConfig.class);

    @Bean
    public StorageClient storageClient(FileProperties props) {
        FileProperties.Storage cfg = props.getStorage();
        if (cfg.isEnabled()) {
            if (cfg.getAccessKey() == null || cfg.getAccessKey().isBlank()
                    || cfg.getSecretKey() == null || cfg.getSecretKey().isBlank()) {
                log.warn("MinIO 凭据未注入（MINIO_ACCESS_KEY / MINIO_SECRET_KEY 为空），降级为本地磁盘存储");
                return new LocalStorageClient(cfg);
            }
            log.info("file-service 使用 MinIO 存储 endpoint={} bucket={}", cfg.getEndpoint(), cfg.getBucket());
            return new MinioStorageClient(cfg);
        }
        return new LocalStorageClient(cfg);
    }

    @Bean
    public com.campus.file.image.ImageProcessor imageProcessor(FileProperties props) {
        return new com.campus.file.image.ImageProcessor(
                props.getImageMaxEdge(), props.getThumbnailSize(), props.getWatermarkText());
    }
}
