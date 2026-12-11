package com.campus.file.storage;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * AWS Signature Version 4（S3 变体）。
 *
 * <p>MinIO 完整兼容这套算法，因此不必引入 MinIO SDK。规范请求 → 待签名串 → 派生密钥 → 签名；
 * 预签名 URL 与 Authorization 头共用同一套计算，区别在于 payload 哈希占位为 UNSIGNED-PAYLOAD。
 *
 * <p>约束：只做路径风格访问（MinIO 默认），只覆盖 GET/PUT/DELETE，不支持分片上传。
 * 实例不可变，host 在构造时确定，避免多 bucket／多端点场景下静态状态串味。
 */
public final class S3SigV4 {

    private static final DateTimeFormatter AMZ_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
    private static final String ALGORITHM = "AWS4-HMAC-SHA256";
    private static final String UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD";

    /** 空体 SHA256，PUT 空对象时使用。 */
    public static final String EMPTY_SHA256 = sha256Hex("");

    private final String accessKey;
    private final String secretKey;
    private final String region;
    private final String hostHeader;
    private final String scheme;

    public S3SigV4(String accessKey, String secretKey, String region, String endpoint) {
        this.accessKey = accessKey;
        this.secretKey = secretKey;
        this.region = region == null || region.isBlank() ? "us-east-1" : region;
        URI uri = URI.create(endpoint);
        this.hostHeader = uri.getPort() > 0 ? uri.getHost() + ":" + uri.getPort() : uri.getHost();
        this.scheme = uri.getScheme() == null ? "http" : uri.getScheme();
    }

    public String getHostHeader() {
        return hostHeader;
    }

    public String getScheme() {
        return scheme;
    }

    /** 对 PUT/DELETE 这类需要 Authorization 头的请求签名。 */
    public Signed signHeader(String method, String bucket, String objectKey,
                             String payloadHash, ZonedDateTime now) {
        String amzDate = AMZ_DATE.format(now);
        String dateStamp = DATE_STAMP.format(now);
        String canonicalUri = canonicalUri(bucket, objectKey);
        String canonicalHeaders = "host:" + hostHeader + "\n" + "x-amz-content-sha256:" + payloadHash + "\n"
                + "x-amz-date:" + amzDate + "\n";
        String signedHeaders = "host;x-amz-content-sha256;x-amz-date";
        String canonicalRequest = method + "\n" + canonicalUri + "\n" + "" + "\n"
                + canonicalHeaders + "\n" + signedHeaders + "\n" + payloadHash;
        String scope = dateStamp + "/" + region + "/s3/aws4_request";
        String stringToSign = ALGORITHM + "\n" + amzDate + "\n" + scope + "\n" + sha256Hex(canonicalRequest);
        String signature = hmacHex(secretKey, dateStamp, region, stringToSign);
        String authorization = ALGORITHM + " Credential=" + accessKey + "/" + scope
                + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;
        return new Signed(authorization, amzDate, payloadHash);
    }

    /**
     * 生成预签名 GET 查询串（不含 ?）。
     *
     * <p>payload 用 UNSIGNED-PAYLOAD：浏览器直接访问该 URL，服务端无从得知其内容再做哈希。
     */
    public String presignQuery(String bucket, String objectKey, int expireSeconds, ZonedDateTime now) {
        String amzDate = AMZ_DATE.format(now);
        String dateStamp = DATE_STAMP.format(now);
        String canonicalUri = canonicalUri(bucket, objectKey);
        String scope = dateStamp + "/" + region + "/s3/aws4_request";
        List<String[]> params = new ArrayList<>();
        params.add(new String[]{"X-Amz-Algorithm", ALGORITHM});
        params.add(new String[]{"X-Amz-Credential", accessKey + "/" + scope});
        params.add(new String[]{"X-Amz-Date", amzDate});
        params.add(new String[]{"X-Amz-Expires", String.valueOf(expireSeconds)});
        params.add(new String[]{"X-Amz-SignedHeaders", "host"});
        params.sort((a, b) -> a[0].compareTo(b[0]));
        StringBuilder canonicalQuery = new StringBuilder();
        for (String[] p : params) {
            if (canonicalQuery.length() > 0) {
                canonicalQuery.append('&');
            }
            canonicalQuery.append(uriEncode(p[0])).append('=').append(uriEncode(p[1]));
        }
        String canonicalHeaders = "host:" + hostHeader + "\n";
        String canonicalRequest = "GET" + "\n" + canonicalUri + "\n" + canonicalQuery + "\n"
                + canonicalHeaders + "\n" + "host" + "\n" + UNSIGNED_PAYLOAD;
        String stringToSign = ALGORITHM + "\n" + amzDate + "\n" + scope + "\n" + sha256Hex(canonicalRequest);
        String signature = hmacHex(secretKey, dateStamp, region, stringToSign);
        return canonicalQuery + "&X-Amz-Signature=" + signature;
    }

    /** 签名结果，调用方按需取 header。 */
    public static final class Signed {
        public final String authorization;
        public final String amzDate;
        public final String payloadHash;

        Signed(String authorization, String amzDate, String payloadHash) {
            this.authorization = authorization;
            this.amzDate = amzDate;
            this.payloadHash = payloadHash;
        }
    }

    static String canonicalUri(String bucket, String objectKey) {
        StringBuilder sb = new StringBuilder("/");
        sb.append(uriEncode(bucket));
        if (objectKey != null && !objectKey.isEmpty()) {
            sb.append('/');
            String[] segs = objectKey.split("/", -1);
            for (int i = 0; i < segs.length; i++) {
                if (i > 0) {
                    sb.append('/');
                }
                sb.append(uriEncode(segs[i]));
            }
        }
        return sb.toString();
    }

    /** S3 编码规则：除 A-Za-z0-9-_.~ 外全部百分号编码，空格为 %20 而非 +。 */
    static String uriEncode(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length() * 2);
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append(c);
            } else {
                sb.append('%').append(String.format("%02X", b & 0xFF));
            }
        }
        return sb.toString();
    }

    static String sha256Hex(String input) {
        return sha256Hex(input.getBytes(StandardCharsets.UTF_8));
    }

    /** 按字节算摘要：上传体的哈希必须基于原始字节，先转 String 再编码会因字符集往返损坏。 */
    public static String sha256Hex(byte[] input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(input));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    static String hmacHex(String secretKey, String dateStamp, String region, String stringToSign) {
        byte[] kDate = hmac(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), dateStamp);
        byte[] kRegion = hmac(kDate, region);
        byte[] kService = hmac(kRegion, "s3");
        byte[] kSigning = hmac(kService, "aws4_request");
        return hex(hmac(kSigning, stringToSign));
    }

    private static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 不可用", e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
