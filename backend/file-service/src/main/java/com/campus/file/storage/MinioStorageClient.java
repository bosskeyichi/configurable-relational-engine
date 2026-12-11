package com.campus.file.storage;

import com.campus.file.config.FileProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/**
 * 基于 S3 SigV4 的 MinIO 客户端。
 *
 * <p>直接对 MinIO 的 S3 兼容接口发 HTTP，不引 MinIO SDK：本机 Maven 仓库无该构件且外网不通，
 * 引新依赖会导致整个模块无法构建（见 pom.xml 注释）。
 *
 * <p>失败语义：任何非 2xx 响应都抛 {@link StorageException}，由上层转成统一错误码，
 * 不让 HTTP 细节泄漏到业务层。
 */
public class MinioStorageClient implements StorageClient {

    private static final Logger log = LoggerFactory.getLogger(MinioStorageClient.class);

    private final FileProperties.Storage cfg;
    private final S3SigV4 signer;
    private final HttpClient http;
    private final String bucket;

    public MinioStorageClient(FileProperties.Storage cfg) {
        this.cfg = cfg;
        this.bucket = cfg.getBucket();
        this.signer = new S3SigV4(cfg.getAccessKey(), cfg.getSecretKey(), cfg.getRegion(), cfg.getEndpoint());
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @Override
    public void put(String objectKey, InputStream in, long size, String contentType) {
        try {
            byte[] body = in.readAllBytes();
            ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
            String payloadHash = S3SigV4.sha256Hex(body);
            S3SigV4.Signed signed = signer.signHeader("PUT", bucket, objectKey, payloadHash, now);
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(objectUri(objectKey)))
                    .timeout(Duration.ofSeconds(30))
                    .header("Authorization", signed.authorization)
                    .header("x-amz-date", signed.amzDate)
                    .header("x-amz-content-sha256", signed.payloadHash)
                    .header("Content-Type", contentType == null ? "application/octet-stream" : contentType)
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() / 100 != 2) {
                throw new StorageException("MinIO 上传失败 status=" + resp.statusCode() + " body=" + brief(resp.body()));
            }
            log.debug("uploaded key={} size={}", objectKey, size);
        } catch (IOException e) {
            throw new StorageException("MinIO 不可达：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageException("MinIO 上传被中断", e);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
            S3SigV4.Signed signed = signer.signHeader("DELETE", bucket, objectKey, S3SigV4.EMPTY_SHA256, now);
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(objectUri(objectKey)))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", signed.authorization)
                    .header("x-amz-date", signed.amzDate)
                    .header("x-amz-content-sha256", signed.payloadHash)
                    .DELETE()
                    .build();
            HttpResponse<Void> resp = http.send(req, HttpResponse.BodyHandlers.discarding());
            // 404 视为已删除，调用方关心的是"最终不存在"
            if (resp.statusCode() / 100 != 2 && resp.statusCode() != 404) {
                throw new StorageException("MinIO 删除失败 status=" + resp.statusCode());
            }
        } catch (IOException e) {
            throw new StorageException("MinIO 不可达：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageException("MinIO 删除被中断", e);
        }
    }

    @Override
    public String presignedGetUrl(String objectKey, int expireSeconds, String fileName) {
        ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
        String query = signer.presignQuery(bucket, objectKey, expireSeconds, now);
        StringBuilder url = new StringBuilder();
        url.append(signer.getScheme()).append("://").append(signer.getHostHeader())
                .append(S3SigV4.canonicalUri(bucket, objectKey)).append('?').append(query);
        if (fileName != null && !fileName.isBlank()) {
            // 让浏览器按原文件名下载；response-content-disposition 需在签名后追加，
            // MinIO 默认不校验未签名的 response-* 参数。
            url.append("&response-content-disposition=")
                    .append(S3SigV4.uriEncode("attachment; filename=\"" + fileName + "\""));
        }
        String base = cfg.getPublicBaseUrl();
        if (base != null && !base.isBlank()) {
            // 对外地址与内网 endpoint 不同的场景（Nginx 反代）：用 publicBaseUrl 替换 scheme+host
            String pathAndQuery = url.substring(url.indexOf("/" + bucket));
            return trimSlash(base) + pathAndQuery;
        }
        return url.toString();
    }

    @Override
    public String type() {
        return "MINIO";
    }

    private String objectUri(String objectKey) {
        return signer.getScheme() + "://" + signer.getHostHeader() + S3SigV4.canonicalUri(bucket, objectKey);
    }

    private static String trimSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private static String brief(String body) {
        if (body == null) {
            return "";
        }
        return body.length() > 200 ? body.substring(0, 200) : body;
    }
}
