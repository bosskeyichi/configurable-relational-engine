package com.campus.file.domain;

import com.campus.common.api.ErrorCode;
import com.campus.common.exception.BizException;
import com.campus.file.config.FileProperties;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;

/**
 * 上传前校验：扩展名白名单 + 大小上限（ADR-14 / 契约 §8.1）。
 *
 * <p>只认扩展名而不嗅探魔数，是刻意取舍：嗅探需要读全量字节并维护签名库，
 * 对项目规模过重；真正的防线是"对象存储不可执行 + 下载走签名 URL"，扩展名只做入门筛子。
 * 但会拦截可执行/脚本类扩展名（即便有人误加进白名单），这条是硬性红线。
 */
@Component
public class FileTypeValidator {

    private static final Set<String> FORBIDDEN = Set.of(
            "exe", "bat", "cmd", "sh", "ps1", "jsp", "jspx", "php", "asp", "aspx", "jar", "war", "class", "dll");

    private final FileProperties props;

    public FileTypeValidator(FileProperties props) {
        this.props = props;
    }

    /**
     * 校验并返回规范化的小写扩展名。
     *
     * @throws BizException 40007 类型不支持 / 40008 文件过大
     */
    public String check(String originalFilename, long size) {
        if (size <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "文件为空");
        }
        if (size > props.getMaxFileSize()) {
            throw new BizException(ErrorCode.FILE_TOO_LARGE,
                    "单文件上限 " + (props.getMaxFileSize() / 1024 / 1024) + "MB");
        }
        String ext = extensionOf(originalFilename);
        if (ext.isEmpty()) {
            throw new BizException(ErrorCode.FILE_TYPE_UNSUPPORTED, "缺少扩展名");
        }
        if (FORBIDDEN.contains(ext)) {
            throw new BizException(ErrorCode.FILE_TYPE_UNSUPPORTED, "禁止上传可执行文件：" + ext);
        }
        boolean allowed = props.getAllowedExtensions().stream()
                .map(s -> s.toLowerCase(Locale.ROOT))
                .anyMatch(s -> s.equals(ext));
        if (!allowed) {
            throw new BizException(ErrorCode.FILE_TYPE_UNSUPPORTED, "不支持的扩展名：" + ext);
        }
        return ext;
    }

    /** 是否图片类扩展名，决定要不要走压缩/缩略图。 */
    public static boolean isImage(String ext) {
        return "jpg".equals(ext) || "jpeg".equals(ext) || "png".equals(ext)
                || "webp".equals(ext) || "gif".equals(ext) || "bmp".equals(ext);
    }

    /** 推断 Content-Type；只覆盖白名单内的类型，未知一律 octet-stream。 */
    public static String contentTypeOf(String ext) {
        return switch (ext) {
            case "jpg", "jpeg" -> "image/jpeg";
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            case "gif" -> "image/gif";
            case "bmp" -> "image/bmp";
            case "pdf" -> "application/pdf";
            case "doc" -> "application/msword";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xls" -> "application/vnd.ms-excel";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            default -> "application/octet-stream";
        };
    }

    static String extensionOf(String filename) {
        if (filename == null) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
