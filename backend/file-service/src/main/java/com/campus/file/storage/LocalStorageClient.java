package com.campus.file.storage;

import com.campus.file.config.FileProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/**
 * 本地磁盘存储，用于没有 MinIO 的自检环境。
 *
 * <p>返回的 URL 指向本服务的 {@code /api/files/raw/**} 直出端点，仍需走鉴权与防盗链，
 * 保证"降级只换存储介质，不降低访问控制"。
 */
public class LocalStorageClient implements StorageClient {

    private static final Logger log = LoggerFactory.getLogger(LocalStorageClient.class);

    private final Path root;
    private final String publicBaseUrl;

    public LocalStorageClient(FileProperties.Storage cfg) {
        this.root = Paths.get(cfg.getLocalDir()).toAbsolutePath().normalize();
        this.publicBaseUrl = cfg.getPublicBaseUrl() == null ? "" : cfg.getPublicBaseUrl();
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new StorageException("本地存储目录不可创建：" + root, e);
        }
        log.info("file-service 使用本地磁盘存储，root={}", root);
    }

    @Override
    public void put(String objectKey, InputStream in, long size, String contentType) {
        Path target = resolve(objectKey);
        try {
            Files.createDirectories(target.getParent());
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new StorageException("本地写入失败：" + objectKey, e);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            Files.deleteIfExists(resolve(objectKey));
        } catch (IOException e) {
            throw new StorageException("本地删除失败：" + objectKey, e);
        }
    }

    @Override
    public String presignedGetUrl(String objectKey, int expireSeconds, String fileName) {
        String encoded = objectKey.split("/").length == 0 ? objectKey
                : java.util.Arrays.stream(objectKey.split("/"))
                        .map(s -> URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"))
                        .reduce((a, b) -> a + "/" + b).orElse(objectKey);
        return trimSlash(publicBaseUrl) + "/api/files/raw/" + encoded;
    }

    /** 直出端点用：把对象键还原为磁盘路径，拒绝路径穿越。 */
    public Path resolve(String objectKey) {
        Path p = root.resolve(objectKey).normalize();
        if (!p.startsWith(root)) {
            throw new StorageException("非法对象键：" + objectKey);
        }
        return p;
    }

    @Override
    public String type() {
        return "LOCAL";
    }

    private static String trimSlash(String s) {
        return s != null && s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
