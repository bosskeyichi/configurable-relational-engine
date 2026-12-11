package com.campus.file.service;

import com.campus.common.api.ErrorCode;
import com.campus.common.exception.BizException;
import com.campus.file.config.FileProperties;
import com.campus.file.domain.FileObject;
import com.campus.file.domain.FileTypeValidator;
import com.campus.file.dto.QuotaVO;
import com.campus.file.dto.UploadResultVO;
import com.campus.file.image.ImageProcessor;
import com.campus.file.repository.FileRepository;
import com.campus.file.storage.StorageException;
import com.campus.file.storage.StorageClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

/**
 * 文件业务：校验 → 处理 → 存对象 → 落库 → 返回签名 URL。
 *
 * <p>顺序刻意如此：先校验（不消耗配额与存储），再占配额（数据库原子判断），
 * 占到了才真正写对象存储；写存储失败会把配额退回，避免"占了额度却没有文件"。
 */
@Service
public class FileStorageService {

    private static final Logger log = LoggerFactory.getLogger(FileStorageService.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final FileProperties props;
    private final FileTypeValidator validator;
    private final ImageProcessor imageProcessor;
    private final StorageClient storage;
    private final FileRepository repository;

    public FileStorageService(FileProperties props, FileTypeValidator validator,
                              ImageProcessor imageProcessor, StorageClient storage,
                              FileRepository repository) {
        this.props = props;
        this.validator = validator;
        this.imageProcessor = imageProcessor;
        this.storage = storage;
        this.repository = repository;
    }

    /**
     * 上传。
     *
     * @param file     前端 multipart 文件
     * @param bizType  AVATAR / ATTACHMENT / EXPORT（契约 §8.1）
     * @param bizId    业务主键，可空
     * @param uploader 当前用户 ID
     */
    public UploadResultVO upload(MultipartFile file, String bizType, String bizId, long uploader) {
        String originalName = file.getOriginalFilename();
        if (originalName == null || originalName.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "缺少文件名");
        }
        // MultipartFile#getSize 在部分容器下是 0，先按流长度兜底，避免绕过大小校验
        long declared = file.getSize();
        String ext = validator.check(originalName, declared > 0 ? declared : 1L);

        byte[] raw;
        try {
            raw = file.getBytes();
        } catch (IOException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "读取上传内容失败");
        }
        // 以实际字节长度再校验一次：声明大小可被伪造，字节数不会
        validator.check(originalName, raw.length);

        String safeName = sanitize(originalName);
        byte[] mainBytes = raw;
        byte[] thumbBytes = null;
        String storeExt = ext;
        String contentType = FileTypeValidator.contentTypeOf(ext);
        if (FileTypeValidator.isImage(ext)) {
            ImageProcessor.Result r = imageProcessor.process(raw);
            if (r.decoded && r.main != null) {
                mainBytes = r.main;
                thumbBytes = r.thumb;
                storeExt = r.mainExt == null ? ext : r.mainExt;
                contentType = "image/jpeg";
            }
            // 未解码（如 WebP）：原样保存，thumbBytes 保持 null
        }

        if (!repository.tryReserve(uploader, mainBytes.length)) {
            throw new BizException(ErrorCode.QUOTA_EXCEEDED,
                    "配额不足，上限 " + (props.getUserQuota() / 1024 / 1024) + "MB");
        }

        String objectKey = buildKey(bizType, uploader, storeExt);
        String thumbKey = thumbBytes == null ? null : objectKey.replace("." + storeExt, "_thumb.jpg");
        try {
            storage.put(objectKey, new ByteArrayInputStream(mainBytes), mainBytes.length, contentType);
            if (thumbKey != null) {
                storage.put(thumbKey, new ByteArrayInputStream(thumbBytes), thumbBytes.length, "image/jpeg");
            }
        } catch (StorageException e) {
            repository.release(uploader, mainBytes.length);
            log.error("存储写入失败，已退回配额 user={} key={}", uploader, objectKey, e);
            throw new BizException(ErrorCode.DOWNSTREAM_UNAVAILABLE, "文件存储不可用");
        } catch (RuntimeException e) {
            repository.release(uploader, mainBytes.length);
            throw e;
        }

        FileObject o = new FileObject();
        o.setFileName(safeName);
        o.setObjectKey(objectKey);
        o.setBucket(storage.type());
        o.setSize((long) mainBytes.length);
        o.setMimeType(contentType);
        o.setBizType(bizType);
        o.setBizId(bizId);
        o.setUploaderId(uploader);
        o.setThumbKey(thumbKey);
        o.setMd5(md5(raw));
        long id = repository.insert(o);
        if (id < 0) {
            repository.release(uploader, mainBytes.length);
            storage.delete(objectKey);
            if (thumbKey != null) {
                storage.delete(thumbKey);
            }
            throw new BizException(ErrorCode.DOWNSTREAM_UNAVAILABLE, "文件记录写入失败");
        }

        UploadResultVO vo = new UploadResultVO();
        vo.setFileId(id);
        vo.setFileName(safeName);
        vo.setSize((long) mainBytes.length);
        vo.setMimeType(contentType);
        vo.setExpiresIn(props.getUrlExpireSeconds());
        vo.setUrl(storage.presignedGetUrl(objectKey, props.getUrlExpireSeconds(), safeName));
        if (thumbKey != null) {
            vo.setThumbUrl(storage.presignedGetUrl(thumbKey, props.getUrlExpireSeconds(), safeName));
        }
        return vo;
    }

    /** 取签名 URL；越权与不存在都用 404 表达，避免枚举他人文件 ID。 */
    public String urlOf(long fileId, Integer expiresIn, long requester, boolean admin) {
        FileObject o = requireReadable(fileId, requester, admin);
        int ttl = normalizeExpire(expiresIn);
        return storage.presignedGetUrl(o.getObjectKey(), ttl, o.getFileName());
    }

    /** 删除：仅上传者或管理员。 */
    public void delete(long fileId, long requester, boolean admin) {
        FileObject o = repository.findById(fileId);
        if (o == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "文件不存在");
        }
        if (!admin && o.getUploaderId() != requester) {
            throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN, "只能删除自己上传的文件");
        }
        try {
            storage.delete(o.getObjectKey());
            if (o.getThumbKey() != null) {
                storage.delete(o.getThumbKey());
            }
        } catch (StorageException e) {
            log.warn("对象删除失败，仅软删记录 fileId={} key={}", fileId, o.getObjectKey(), e);
        }
        repository.markDeleted(fileId);
        repository.release(o.getUploaderId(), o.getSize());
    }

    public QuotaVO quota(long userId) {
        FileRepository.Quota q = repository.quota(userId);
        return new QuotaVO(q.getUsedBytes(), q.getLimitBytes(), q.getFileCount());
    }

    /** 读权限：本人或管理员；其余按"不存在"处理（403 会泄漏 ID 有效性）。 */
    public FileObject requireReadable(long fileId, long requester, boolean admin) {
        FileObject o = repository.findById(fileId);
        if (o == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "文件不存在");
        }
        if (admin || o.getUploaderId() == requester) {
            return o;
        }
        // bizType=AVATAR 的头像对已登录用户可见：头像本身就是给别人看的
        if ("AVATAR".equals(o.getBizType())) {
            return o;
        }
        throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN, "无权访问该文件");
    }

    public StorageClient storage() {
        return storage;
    }

    private int normalizeExpire(Integer expiresIn) {
        if (expiresIn == null || expiresIn <= 0) {
            return props.getUrlExpireSeconds();
        }
        return Math.min(expiresIn, props.getUrlExpireMaxSeconds());
    }

    /**
     * 对象键：{bizType}/{yyyyMMdd}/{uploader}/{uuid}.{ext}
     *
     * <p>含日期与用户目录便于人工排查与按前缀清理；UUID 保证不可猜测（ADR-14 要求）。
     */
    private String buildKey(String bizType, long uploader, String ext) {
        String type = bizType == null ? "ATTACHMENT" : bizType.toLowerCase(Locale.ROOT);
        String uuid = UUID.randomUUID().toString().replace("-", "");
        return type + "/" + LocalDate.now().format(DAY) + "/" + uploader + "/" + uuid + "." + ext;
    }

    /** 去掉路径分隔与控制字符，防止在 Content-Disposition 里注入头。 */
    static String sanitize(String name) {
        String s = name.replace("\\", "/");
        int slash = s.lastIndexOf('/');
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        s = s.replaceAll("[\\r\\n\"\\u0000-\\u001F]", "_");
        return s.length() > 200 ? s.substring(s.length() - 200) : s;
    }

    static String md5(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(bytes);
            StringBuilder sb = new StringBuilder(32);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }
}
