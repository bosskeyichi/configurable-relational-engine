package com.campus.data.controller;

import com.campus.common.api.ErrorCode;
import com.campus.common.api.PageQuery;
import com.campus.common.api.PageResult;
import com.campus.common.api.R;
import com.campus.common.exception.BizException;
import com.campus.data.dto.DictTableVO;
import com.campus.data.dto.JobVO;
import com.campus.data.dto.OverviewVO;
import com.campus.data.dto.QualityVO;
import com.campus.data.dto.TriggerResultVO;
import com.campus.data.service.DictService;
import com.campus.data.service.JobService;
import com.campus.data.service.OdsQueryService;
import com.campus.data.service.OverviewService;
import com.campus.data.service.PortraitQueryService;
import com.campus.data.service.QualityService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 数据与湖仓接口（API 契约 §3.1–§3.5）。
 *
 * <p>权限点前缀 data:*（L2），数据范围（L3）由网关与 user-service 的 DataScope 负责；
 * 本服务返回的是全校汇总数据，仅 ADMIN/TEACHER 可达。
 */
@RestController
@RequestMapping("/api/data")
public class DataController {

    private final OverviewService overviewService;
    private final JobService jobService;
    private final QualityService qualityService;
    private final DictService dictService;
    private final OdsQueryService odsQueryService;
    private final PortraitQueryService portraitQueryService;

    public DataController(OverviewService overviewService, JobService jobService,
                          QualityService qualityService, DictService dictService,
                          OdsQueryService odsQueryService, PortraitQueryService portraitQueryService) {
        this.overviewService = overviewService;
        this.jobService = jobService;
        this.qualityService = qualityService;
        this.dictService = dictService;
        this.odsQueryService = odsQueryService;
        this.portraitQueryService = portraitQueryService;
    }

    /** §3.1 数据概览。 */
    @GetMapping("/overview")
    @PreAuthorize("hasAuthority('data:overview:read')")
    public R<OverviewVO> overview() {
        return R.ok(overviewService.overview());
    }

    /** §3.2 湖仓作业列表。 */
    @GetMapping("/jobs")
    @PreAuthorize("hasAuthority('data:job:read')")
    public R<PageResult<JobVO>> jobs(@RequestParam(required = false) Integer page,
                                     @RequestParam(required = false) Integer size,
                                     @RequestParam(required = false) String jobType,
                                     @RequestParam(required = false) String status) {
        long p = PageQuery.checkPage(page);
        long s = PageQuery.checkSize(size);
        return R.ok(jobService.listJobs((int) p, (int) s, jobType, status));
    }

    /** §3.3 手动触发作业（ADMIN）。 */
    @PostMapping("/jobs/{jobName}/trigger")
    @PreAuthorize("hasAuthority('data:job:trigger')")
    public R<TriggerResultVO> trigger(@PathVariable String jobName,
                                      @RequestBody(required = false) TriggerRequest request) {
        LocalDate bizDate = request == null ? null : request.getBizDate();
        return R.ok(jobService.trigger(jobName, bizDate));
    }

    /** §3.4 数据质量报告。 */
    @GetMapping("/quality/{bizDate}")
    @PreAuthorize("hasAuthority('data:quality:read')")
    public R<QualityVO> quality(@PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate bizDate) {
        return R.ok(qualityService.byDate(bizDate));
    }

    /** §3.5 数据字典（白名单视图，供 AI 注入）。 */
    @GetMapping("/dict/tables")
    @PreAuthorize("hasAuthority('data:dict:read')")
    public R<List<DictTableVO>> dictTables() {
        return R.ok(dictService.tables());
    }

    /** ODS 行数（指定表）。表名白名单校验见 OdsQueryService。 */
    @GetMapping("/ods/counts")
    @PreAuthorize("hasAuthority('data:ods:read')")
    public R<Map<String, Long>> odsCounts(@RequestParam List<String> tables) {
        return R.ok(odsQueryService.rowCounts(tables));
    }

    /** 消费流水分页（最新在前）。 */
    @GetMapping("/ods/consume")
    @PreAuthorize("hasAuthority('data:ods:read')")
    public R<PageResult<Map<String, Object>>> consume(@RequestParam(required = false) Integer page,
                                                     @RequestParam(required = false) Integer size,
                                                     @RequestParam(required = false) Long studentId) {
        long p = PageQuery.checkPage(page);
        long s = PageQuery.checkSize(size);
        if (studentId != null) {
            return R.ok(odsQueryService.consumeByStudent(studentId, p, s));
        }
        return R.ok(odsQueryService.latestConsume(p, s));
    }

    /** 班级学生分页（供 graph/report 二次加工）。 */
    @GetMapping("/ods/students")
    @PreAuthorize("hasAuthority('data:ods:read')")
    public R<PageResult<Map<String, Object>>> students(@RequestParam Long classId,
                                                      @RequestParam(required = false) Integer page,
                                                      @RequestParam(required = false) Integer size) {
        if (classId == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "classId 必填");
        }
        return R.ok(odsQueryService.studentsByClass(classId, PageQuery.checkPage(page), PageQuery.checkSize(size)));
    }

    /** 画像产出就绪度（数据侧口径；画像字段查询在 user-service §2.3）。 */
    @GetMapping("/portrait/readiness/{bizDate}")
    @PreAuthorize("hasAuthority('data:portrait:read')")
    public R<Map<String, Object>> portraitReadiness(
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate bizDate) {
        return R.ok(portraitQueryService.readiness(bizDate));
    }

    /** §3.3 请求体：bizDate 可选，缺省按当天补跑。 */
    public static class TriggerRequest {
        private LocalDate bizDate;

        public LocalDate getBizDate() { return bizDate; }
        public void setBizDate(LocalDate bizDate) { this.bizDate = bizDate; }
    }
}
