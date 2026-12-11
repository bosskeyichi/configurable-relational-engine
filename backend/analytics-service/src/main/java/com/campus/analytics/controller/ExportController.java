package com.campus.analytics.controller;

import com.campus.analytics.common.ApiResponse;
import com.campus.analytics.common.BizException;
import com.campus.analytics.common.ErrorCode;
import com.campus.analytics.dto.ExportRequest;
import com.campus.analytics.dto.ExportTaskVO;
import com.campus.analytics.service.ExportService;
import jakarta.validation.Valid;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** 报表导出与任务查询（契约 §9.3 / §9.4）。 */
@RestController
@RequestMapping("/api/analytics")
public class ExportController {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ExportController.class);

    private final ExportService exportService;

    public ExportController(ExportService exportService) {
        this.exportService = exportService;
    }

    /**
     * 发起导出。operatorId 由网关注入的 X-User-Id 提供（§0.4），
     * 缺失时按 -1 处理（匿名），并发闸门对匿名统一计数。
     */
    @PostMapping("/export")
    public ApiResponse<ExportTaskVO> export(@Valid @RequestBody ExportRequest req,
                                             @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        return ApiResponse.ok(exportService.export(req, userId == null ? -1L : userId));
    }

    @GetMapping("/export/{taskId}")
    public ApiResponse<ExportTaskVO> status(@PathVariable String taskId) {
        return ApiResponse.ok(exportService.status(taskId));
    }

    /** 文件下载；生产环境应由 file-service 出 MinIO 预签名地址，此处给 lite 档本地直下。 */
    @GetMapping("/export/download/{fileId}")
    public ResponseEntity<Resource> download(@PathVariable Long fileId,
                                              @RequestHeader(value = "X-Task-Id", required = false) String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "缺少 X-Task-Id 头");
        }
        Path path = exportService.artifact(taskId);
        if (path == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "导出文件不存在或已过期");
        }
        Resource resource = new FileSystemResource(path);
        String name = businessFileName(taskId, path);
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(resource);
    }

    /**
     * 下载文件名取业务名（如「学生画像_20261205.xlsx」），不取磁盘文件名。
     *
     * <p>为什么不能直接用 {@code path.getFileName()}：写盘用的是 taskId
     * （{@code exp-f11aa9b603ef.xlsx}），业务名只存在 {@code export_task.file_name} 里。
     * 直接下发磁盘名会让任何不经过前端的调用方（其它服务、curl、移动端）都拿到任务号。
     *
     * <p>t71 是前端绕行（VO.fileName 优先、响应头次之、taskId 兜底），本方法修的是根因。
     *
     * <p>查不到业务名时回落到磁盘名而不是报错：文件已经在手上了，
     * 为一个展示名让下载失败是本末倒置。
     */
    private String businessFileName(String taskId, Path path) {
        try {
            ExportTaskVO vo = exportService.status(taskId);
            if (vo != null && vo.getFileName() != null && !vo.getFileName().isBlank()) {
                return vo.getFileName();
            }
        } catch (RuntimeException e) {
            // 任务记录查不到（已被清理）时不能让下载整体失败：文件名是展示细节，
            // 而文件本身已经确认存在。降级为磁盘名并留痕，便于排查「为什么下载名是任务号」。
            log.warn("下载文件名回落磁盘名 taskId={} err={}", taskId, e.getMessage());
        }
        return path.getFileName().toString();
    }
}
