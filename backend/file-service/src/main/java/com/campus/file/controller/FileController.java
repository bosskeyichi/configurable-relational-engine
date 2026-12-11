package com.campus.file.controller;

import com.campus.common.api.R;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.api.ErrorCode;
import com.campus.common.exception.BizException;
import com.campus.common.web.UserContext;
import com.campus.file.config.FileProperties;
import com.campus.file.domain.FileObject;
import com.campus.file.dto.QuotaVO;
import com.campus.file.dto.UploadResultVO;
import com.campus.file.dto.UrlVO;
import com.campus.file.service.FileStorageService;
import com.campus.file.storage.LocalStorageClient;
import com.campus.file.storage.StorageClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 文件接口（契约 §8，:8088）。
 *
 * <p>鉴权由网关的 X-User-* 头还原（IdentityHeaderFilter），本层只做"是否登录"与"是否本人/管理员"判定，
 * 不复刻网关的角色白名单。
 */
@RestController
@RequestMapping("/api/files")
public class FileController {

    private static final Logger log = LoggerFactory.getLogger(FileController.class);

    private final FileStorageService service;
    private final FileProperties props;

    public FileController(FileStorageService service, FileProperties props) {
        this.service = service;
        this.props = props;
    }

    /** §8.1 上传。bizType 只接受三个枚举值，其余按参数错误处理。 */
    @PostMapping("/upload")
    public R<UploadResultVO> upload(@RequestParam("file") MultipartFile file,
                                    @RequestParam(value = "bizType", defaultValue = "ATTACHMENT") String bizType,
                                    @RequestParam(value = "bizId", required = false) String bizId) {
        String type = bizType.toUpperCase(java.util.Locale.ROOT);
        if (!"AVATAR".equals(type) && !"ATTACHMENT".equals(type) && !"EXPORT".equals(type)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "bizType 只能是 AVATAR / ATTACHMENT / EXPORT");
        }
        UserPrincipal me = UserContext.require();
        checkReferer();
        return R.ok(service.upload(file, type, bizId, me.getUserId()));
    }

    /** §8.2 签名 URL。 */
    @GetMapping("/{fileId}/url")
    public R<UrlVO> url(@PathVariable("fileId") long fileId,
                        @RequestParam(value = "expiresIn", required = false) Integer expiresIn) {
        UserPrincipal me = UserContext.require();
        checkReferer();
        String url = service.urlOf(fileId, expiresIn, me.getUserId(), isAdmin(me));
        int ttl = expiresIn == null || expiresIn <= 0
                ? props.getUrlExpireSeconds()
                : Math.min(expiresIn, props.getUrlExpireMaxSeconds());
        return R.ok(new UrlVO(url, ttl));
    }

    /** §8.3 删除。 */
    @DeleteMapping("/{fileId}")
    public R<Void> delete(@PathVariable("fileId") long fileId) {
        UserPrincipal me = UserContext.require();
        service.delete(fileId, me.getUserId(), isAdmin(me));
        return R.ok();
    }

    /** §8.4 配额。 */
    @GetMapping("/quota")
    public R<QuotaVO> quota() {
        UserPrincipal me = UserContext.require();
        return R.ok(service.quota(me.getUserId()));
    }

    /**
     * 本地存储档的直出端点。
     *
     * <p>仅在存储实现为 {@link LocalStorageClient} 时存在实际内容；MinIO 档下该路径返回 404，
     * 因为对象由 MinIO 直接提供。保留此端点是为了让"本地降级"也能用同一套前端代码。
     */
    @GetMapping("/raw/**")
    public ResponseEntity<Resource> raw(jakarta.servlet.http.HttpServletRequest request) {
        UserPrincipal me = UserContext.require();
        StorageClient storage = service.storage();
        if (!(storage instanceof LocalStorageClient local)) {
            return ResponseEntity.notFound().build();
        }
        String full = request.getRequestURI();
        String prefix = request.getContextPath() + "/api/files/raw/";
        String key = URLDecoder.decode(full.substring(full.indexOf(prefix) + prefix.length()), StandardCharsets.UTF_8);
        Path path = local.resolve(key);
        if (!Files.isReadable(path)) {
            return ResponseEntity.notFound().build();
        }
        Resource res = new FileSystemResource(path);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .body(res);
    }

    /** 管理端：查看自身可见的文件元数据，仅用于联调与演示。 */
    @GetMapping("/{fileId}/meta")
    public R<FileObject> meta(@PathVariable("fileId") long fileId) {
        UserPrincipal me = UserContext.require();
        FileObject o = service.requireReadable(fileId, me.getUserId(), isAdmin(me));
        return R.ok(o);
    }

    private static boolean isAdmin(UserPrincipal me) {
        return me.hasRole("ADMIN");
    }

    /**
     * 防盗链（ADR-14）：开启时校验 Referer 主机在白名单内。
     *
     * <p>Referer 缺失直接放行——浏览器地址栏直达、移动端 WebView、命令行调试都不会带，
     * 拦住它们只会制造"复制链接打不开"的假故障，而真正的防线是签名 URL 的时效。
     */
    private void checkReferer() {
        if (!props.isRefererCheckEnabled()) {
            return;
        }
        org.springframework.web.context.request.ServletRequestAttributes attrs =
                (org.springframework.web.context.request.ServletRequestAttributes)
                        org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return;
        }
        String referer = attrs.getRequest().getHeader("Referer");
        if (referer == null || referer.isBlank()) {
            return;
        }
        boolean ok = props.getRefererHosts().stream().anyMatch(h -> referer.contains(h));
        if (!ok) {
            log.warn("防盗链拦截 referer={}", referer);
            throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN, "来源站点不允许访问该文件");
        }
    }
}
