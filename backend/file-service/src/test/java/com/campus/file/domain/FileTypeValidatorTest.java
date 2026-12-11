package com.campus.file.domain;

import com.campus.common.api.ErrorCode;
import com.campus.common.exception.BizException;
import com.campus.file.config.FileProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 上传校验规则（ADR-14 / 契约 §8.1 错误码）。 */
class FileTypeValidatorTest {

    private FileProperties props() {
        FileProperties p = new FileProperties();
        p.setMaxFileSize(10L * 1024 * 1024);
        return p;
    }

    @Test
    void 白名单内扩展名应通过并返回小写() {
        FileTypeValidator v = new FileTypeValidator(props());
        assertEquals("png", v.check("Avatar.PNG", 1024));
        assertEquals("xlsx", v.check("报表.xlsx", 1024));
    }

    @Test
    void 超限应报40008() {
        FileTypeValidator v = new FileTypeValidator(props());
        BizException e = assertThrows(BizException.class,
                () -> v.check("a.png", 10L * 1024 * 1024 + 1));
        assertEquals(ErrorCode.FILE_TOO_LARGE, e.getErrorCode());
    }

    @Test
    void 非白名单扩展名应报40007() {
        FileTypeValidator v = new FileTypeValidator(props());
        BizException e = assertThrows(BizException.class, () -> v.check("a.txt", 100));
        assertEquals(ErrorCode.FILE_TYPE_UNSUPPORTED, e.getErrorCode());
    }

    @Test
    void 可执行文件即使大小时合规也必须拒绝() {
        FileTypeValidator v = new FileTypeValidator(props());
        for (String name : new String[]{"x.exe", "x.bat", "x.sh", "x.jsp", "x.jar"}) {
            BizException e = assertThrows(BizException.class, () -> v.check(name, 100), name);
            assertEquals(ErrorCode.FILE_TYPE_UNSUPPORTED, e.getErrorCode(), name);
        }
    }

    @Test
    void 空文件应报参数错误() {
        FileTypeValidator v = new FileTypeValidator(props());
        BizException e = assertThrows(BizException.class, () -> v.check("a.png", 0));
        assertEquals(ErrorCode.PARAM_INVALID, e.getErrorCode());
    }

    @Test
    void 图片类型判定应覆盖白名单内格式() {
        assertTrue(FileTypeValidator.isImage("png"));
        assertTrue(FileTypeValidator.isImage("webp"));
        assertFalse(FileTypeValidator.isImage("pdf"));
        assertEquals("image/jpeg", FileTypeValidator.contentTypeOf("jpg"));
    }
}
