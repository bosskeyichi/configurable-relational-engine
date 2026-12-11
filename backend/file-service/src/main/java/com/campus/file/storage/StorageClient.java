package com.campus.file.storage;

import java.io.InputStream;

/**
 * 对象存储的最小操作集。
 *
 * <p>之所以自建接口而不是直接用 MinIO SDK：本机 Maven 仓库无 io.minio 且外网不通
 * （settings.xml 指向的 aliyun 镜像连不上），引新依赖会让整个模块无法构建。
 * 这里用 JDK 自带 HttpClient + HMAC-SHA256 实现 S3 SigV4，MinIO 兼容该协议。
 */
public interface StorageClient {

    /** 上传对象。contentType 会被写入对象元数据，影响浏览器直接打开时的行为。 */
    void put(String objectKey, InputStream in, long size, String contentType);

    /** 删除对象；不存在时不应抛错。 */
    void delete(String objectKey);

    /** 生成预签名下载 URL。expireSeconds 由调用方按契约限制在 86400 内。 */
    String presignedGetUrl(String objectKey, int expireSeconds, String fileName);

    /** 存储类型标识，写日志与状态接口用。 */
    String type();
}
