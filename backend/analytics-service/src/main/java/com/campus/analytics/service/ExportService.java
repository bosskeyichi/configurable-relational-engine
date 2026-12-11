package com.campus.analytics.service;

import com.campus.analytics.common.BizException;
import com.campus.analytics.common.ErrorCode;
import com.campus.analytics.config.AnalyticsProperties;
import com.campus.analytics.dto.ExportRequest;
import com.campus.analytics.dto.ExportTaskVO;
import com.campus.analytics.export.ExcelRenderer;
import com.campus.analytics.export.PdfRenderer;
import com.campus.analytics.service.ReportDataService.Report;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 导出编排。
 *
 * <p>同步/异步判定（ADR-04）：行数 ≤5 万同步返回下载信息；>5 万或调用方显式 async=true 转异步，
 * 先落 RUNNING 任务再后台渲染，调用方轮询 §9.4。
 *
 * <p>并发闸门：同一用户 RUNNING 任务超过 2 个直接 40009。
 * 计数以库为准而不是内存，避免多实例部署时各算各的。
 *
 * <p>文件落地：lite 档写本地目录，fileId 为递增占位，真实环境应接 file-service 换取 MinIO 地址。
 */
@Service
public class ExportService {

    private static final Logger log = LoggerFactory.getLogger(ExportService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final ReportDataService reportData;
    private final ExcelRenderer excelRenderer;
    private final PdfRenderer pdfRenderer;
    private final ExportTaskRepository repo;
    private final AnalyticsProperties props;
    private final ObjectMapper mapper;

    /** 任务与产物的内存索引：lite 档单实例足够；多实例应换 Redis。 */
    private final Map<String, Path> artifacts = new ConcurrentHashMap<>();
    private final AtomicLong fileIdSeq = new AtomicLong(2000);

    private final ExecutorService exportPool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "analytics-export");
        t.setDaemon(true);
        return t;
    });

    public ExportService(ReportDataService reportData, ExcelRenderer excelRenderer, PdfRenderer pdfRenderer,
                         ExportTaskRepository repo, AnalyticsProperties props, ObjectMapper mapper) {
        this.reportData = reportData;
        this.excelRenderer = excelRenderer;
        this.pdfRenderer = pdfRenderer;
        this.repo = repo;
        this.props = props;
        this.mapper = mapper;
    }

    public ExportTaskVO export(ExportRequest req, Long operatorId) {
        int running = repo.countRunning(operatorId);
        if (running >= props.getMaxConcurrentExportsPerUser()) {
            throw new BizException(ErrorCode.EXPORT_BUSY);
        }

        Report report = reportData.build(req.getReportType(), req.getParams());
        long rows = report.rows().size();
        boolean needAsync = Boolean.TRUE.equals(req.getAsync()) || rows > props.getSyncRowLimit();

        String taskId = "exp-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        repo.insert(taskId, req.getReportType(), req.getFormat(), needAsync ? "RUNNING" : "RUNNING",
                operatorId, toJson(req.getParams()));

        if (needAsync) {
            exportPool.submit(() -> runAsync(taskId, req, report));
            return ExportTaskVO.running(taskId);
        }
        try {
            Path file = render(taskId, req, report);
            long size = Files.size(file);
            long fileId = fileIdSeq.incrementAndGet();
            String fileName = fileName(req);
            repo.markSuccess(taskId, fileId, fileName, file.toString(), size, rows);
            artifacts.put(taskId, file);
            return ExportTaskVO.success(taskId, fileId, fileName, size, rows, downloadUrl(fileId));
        } catch (Exception e) {
            repo.markFailed(taskId, e.getMessage());
            log.error("export {} failed: {}", taskId, e.getMessage(), e);
            throw new BizException(ErrorCode.INTERNAL, "导出失败: " + e.getMessage());
        }
    }

    private void runAsync(String taskId, ExportRequest req, Report report) {
        try {
            Path file = render(taskId, req, report);
            long size = Files.size(file);
            long fileId = fileIdSeq.incrementAndGet();
            repo.markSuccess(taskId, fileId, fileName(req), file.toString(), size, report.rows().size());
            artifacts.put(taskId, file);
            log.info("export {} done, rows={}, size={}", taskId, report.rows().size(), size);
        } catch (Exception e) {
            repo.markFailed(taskId, e.getMessage());
            log.error("async export {} failed: {}", taskId, e.getMessage(), e);
        }
    }

    private Path render(String taskId, ExportRequest req, Report report) throws IOException {
        Path dir = exportDir();
        Files.createDirectories(dir);
        boolean pdf = "PDF".equalsIgnoreCase(req.getFormat());
        Path file = dir.resolve(taskId + (pdf ? ".pdf" : ".xlsx"));
        try (OutputStream out = Files.newOutputStream(file)) {
            if (pdf) {
                pdfRenderer.render(report, out, title(req.getReportType()));
            } else {
                excelRenderer.render(report, out);
            }
        }
        return file;
    }

    public ExportTaskVO status(String taskId) {
        Map<String, Object> row = repo.find(taskId);
        if (row == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "导出任务不存在: " + taskId);
        }
        ExportTaskVO vo = new ExportTaskVO();
        vo.setTaskId(String.valueOf(row.get("task_id")));
        vo.setStatus(String.valueOf(row.get("status")));
        Object fileId = row.get("file_id");
        if (fileId instanceof Number n) {
            vo.setFileId(n.longValue());
            vo.setDownloadUrl(downloadUrl(n.longValue()));
        }
        vo.setFileName((String) row.get("file_name"));
        Object size = row.get("file_size");
        if (size instanceof Number n) {
            vo.setSize(n.longValue());
        }
        Object rows = row.get("row_count");
        if (rows instanceof Number n) {
            vo.setRowCount(n.longValue());
        }
        Object finished = row.get("finished_at");
        vo.setFinishedAt(finished == null ? null : finished.toString());
        vo.setMessage((String) row.get("error_msg"));
        return vo;
    }

    /** 供下载接口取文件；不存在时返回 null 由 controller 转 404。 */
    public Path artifact(String taskId) {
        Path p = artifacts.get(taskId);
        if (p != null && Files.exists(p)) {
            return p;
        }
        Map<String, Object> row = repo.find(taskId);
        if (row == null) {
            return null;
        }
        Object path = row.get("file_path");
        if (path instanceof String s) {
            Path pp = Path.of(s);
            if (Files.exists(pp)) {
                artifacts.put(taskId, pp);
                return pp;
            }
        }
        return null;
    }

    private Path exportDir() {
        String dir = props.getExportDir();
        if (dir == null || dir.isBlank()) {
            return Path.of(System.getProperty("java.io.tmpdir"), "campus-analytics-export");
        }
        return Path.of(dir);
    }

    private String fileName(ExportRequest req) {
        String day = LocalDateTime.now().format(DAY);
        String ext = "PDF".equalsIgnoreCase(req.getFormat()) ? ".pdf" : ".xlsx";
        return title(req.getReportType()) + "_" + day + ext;
    }

    private String title(String reportType) {
        return switch (reportType) {
            case "STUDENT_PORTRAIT" -> "学生画像";
            case "WARNING_LIST" -> "预警清单";
            case "COURSE_RANK" -> "课程排行";
            case "DEPT_STATS" -> "院系统计";
            default -> "报表";
        };
    }

    private String downloadUrl(long fileId) {
        return "/api/analytics/export/download/" + fileId;
    }

    private String toJson(Object o) {
        try {
            String s = mapper.writeValueAsString(o == null ? Map.of() : o);
            return s.length() > 1900 ? s.substring(0, 1900) : s;
        } catch (Exception e) {
            return "{}";
        }
    }
}
