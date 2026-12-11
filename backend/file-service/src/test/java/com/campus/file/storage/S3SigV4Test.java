package com.campus.file.storage;

import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SigV4 计算校验。
 *
 * <p>断言口径：S3 的规范 URI 采用"逐段编码"，因此路径里可能出现 %2F 形态；
 * 空体 SHA256 是公开常量，用来确认摘要实现没有走字符集往返。
 */
class S3SigV4Test {

    private static final String EMPTY = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    @Test
    void 空体摘要应为标准常量() {
        assertEquals(EMPTY, S3SigV4.EMPTY_SHA256);
        assertEquals(EMPTY, S3SigV4.sha256Hex(new byte[0]));
    }

    @Test
    void 规范路径应逐段编码且保留斜杠分隔() {
        assertEquals("/campus-file/avatar/20210001/a.png",
                S3SigV4.canonicalUri("campus-file", "avatar/20210001/a.png"));
    }

    @Test
    void 中文与空格键应按百分号编码且空格不为加号() {
        String uri = S3SigV4.canonicalUri("b", "报告 v1.pdf");
        assertTrue(uri.contains("%20"), "空格必须编码为 %20：" + uri);
        assertFalse(uri.contains("+"), "不得出现加号编码：" + uri);
        assertTrue(uri.startsWith("/b/"));
    }

    @Test
    void 签名结果应可重复且在域名变化时不同() {
        S3SigV4 a = new S3SigV4("ak", "sk", "us-east-1", "http://127.0.0.1:9000");
        S3SigV4 b = new S3SigV4("ak", "sk", "us-east-1", "http://minio.internal:9000");
        ZonedDateTime now = ZonedDateTime.of(2026, 11, 24, 12, 0, 0, 0, ZoneOffset.UTC);
        String qa = a.presignQuery("bkt", "k/a.png", 3600, now);
        String qa2 = a.presignQuery("bkt", "k/a.png", 3600, now);
        String qb = b.presignQuery("bkt", "k/a.png", 3600, now);
        assertEquals(qa, qa2, "同输入必须得到同一签名（无随机量）");
        assertFalse(qa.equals(qb), "Host 参与签名，换了域名签名必然不同");
        assertTrue(qa.contains("X-Amz-Algorithm=AWS4-HMAC-SHA256"));
        assertTrue(qa.contains("X-Amz-Expires=3600"));
        assertTrue(qa.contains("X-Amz-Signature="));
    }

    @Test
    void 头部签名应含凭据与签名头列表() {
        S3SigV4 s = new S3SigV4("AKID", "SECRET", "us-east-1", "http://127.0.0.1:9000");
        ZonedDateTime now = ZonedDateTime.of(2026, 11, 24, 12, 0, 0, 0, ZoneOffset.UTC);
        S3SigV4.Signed signed = s.signHeader("PUT", "bkt", "k.png", S3SigV4.EMPTY_SHA256, now);
        assertTrue(signed.authorization.startsWith("AWS4-HMAC-SHA256 Credential=AKID/"));
        assertTrue(signed.authorization.contains("SignedHeaders=host;x-amz-content-sha256;x-amz-date"));
        assertEquals("20261124T120000Z", signed.amzDate);
    }
}
