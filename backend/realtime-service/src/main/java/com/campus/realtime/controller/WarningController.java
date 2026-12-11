package com.campus.realtime.controller;

import com.campus.realtime.common.ApiResponse;
import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.core.risk.RiskAssessment;
import com.campus.realtime.core.risk.RiskFactor;
import com.campus.realtime.domain.PageResult;
import com.campus.realtime.domain.WarningEventRow;
import com.campus.realtime.service.DataScope;
import com.campus.realtime.service.RiskPredictionService;
import com.campus.realtime.service.WarningService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 预警接口（docs/API契约.md §5.1–§5.4）。
 *
 * <p><b>数据范围（ADR-06 项目负责人确认 Q-C2 的 L3）</b>：COUNSELOR 强制只返回本班数据，
 * 传了非本班 classId 直接 403/30002；STUDENT 只能看自己；TEACHER 走所授课程范围；
 * ADMIN 全校。范围解析见 {@link DataScope}，头由网关注入。</p>
 */
@RestController
@RequestMapping("/api/realtime")
public class WarningController {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final WarningService warningService;
    private final DataScope dataScope;
    private final RiskPredictionService riskPredictionService;

    public WarningController(WarningService warningService, DataScope dataScope,
                             RiskPredictionService riskPredictionService) {
        this.warningService = warningService;
        this.dataScope = dataScope;
        this.riskPredictionService = riskPredictionService;
    }

    /** §5.1 预警列表。 */
    @GetMapping("/warnings")
    public ApiResponse<PageResult<Map<String, Object>>> list(
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "level", required = false) String level,
            @RequestParam(name = "classId", required = false) Long classId,
            @RequestParam(name = "studentId", required = false) Long studentId,
            HttpServletRequest request) {
        if (page < 1 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.PARAM_INVALID, "page≥1 且 1≤size≤200");
        }
        DataScope.Scope scope = dataScope.resolve(request);
        Long effectiveClassId = scope.effectiveClassId(classId);
        Long effectiveStudentId = scope.effectiveStudentId(studentId);

        List<WarningEventRow> rows = warningService.page(status, level, effectiveClassId, effectiveStudentId,
                (page - 1) * size, size);
        long total = warningService.count(status, level, effectiveClassId, effectiveStudentId);

        List<Map<String, Object>> records = new ArrayList<>(rows.size());
        for (WarningEventRow r : rows) {
            records.add(toBrief(r));
        }
        /* 场景隔离：预警事件是校园口径的数据（学生消费/轨迹规则）。
         * 企业/医院账号（带 X-User-Scene 且不是 campus）不应看到校园的
         * 「学生2」预警借壳出现在自己的行业方案页——那些场景的风险
         * 数据源（绩效/随访）还没接入，如实返回空比展示别人的数据诚实。
         * 管理员（无 X-User-Scene）看全部，切场景视图不受影响。 */
        String boundScene = request.getHeader("X-User-Scene");
        if (boundScene != null && !boundScene.isBlank() && !"campus".equalsIgnoreCase(boundScene)) {
            records = new ArrayList<>();
            total = 0;
        }
        return ApiResponse.ok(new PageResult<>(records, total, page, size));
    }

    /** §5.2 预警详情（含 followUps[]）。 */
    @GetMapping("/warnings/{warningId}")
    public ApiResponse<Map<String, Object>> detail(@PathVariable("warningId") long warningId, HttpServletRequest request) {
        WarningEventRow row = warningService.requireWarning(warningId);
        dataScope.assertVisible(request, row);
        Map<String, Object> data = toBrief(row);
        List<Map<String, Object>> followUps = new ArrayList<>();
        row.getFollowUps().forEach(f -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", f.getId());
            m.put("counselorId", f.getCounselorId());
            m.put("remark", f.getRemark());
            m.put("nextFollowAt", f.getNextFollowAt() == null ? null : FMT.format(f.getNextFollowAt()));
            m.put("createdAt", f.getCreatedAt() == null ? null : FMT.format(f.getCreatedAt()));
            followUps.add(m);
        });
        data.put("followUps", followUps);
        return ApiResponse.ok(data);
    }

    /** §5.3 预警跟进（PENDING→FOLLOWING，ADR-16）。 */
    @PutMapping("/warnings/{warningId}/follow")
    public ApiResponse<Map<String, Object>> follow(@PathVariable("warningId") long warningId,
                                                   @RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        WarningEventRow existing = warningService.requireWarning(warningId);
        dataScope.assertVisible(request, existing);
        long counselorId = dataScope.userId(request);
        String remark = str(body, "remark");
        if (remark == null || remark.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "remark 必填");
        }
        int version = intOf(body.get("version"), 0);
        LocalDateTime nextFollowAt = parseDateTime(str(body, "nextFollowAt"));
        WarningEventRow row = warningService.follow(warningId, counselorId, remark, nextFollowAt, version);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", row.getStatus());
        data.put("version", row.getVersion());
        return ApiResponse.ok(data);
    }

    /** §5.4 预警关闭（→ CLOSED）。 */
    @PutMapping("/warnings/{warningId}/close")
    public ApiResponse<Map<String, Object>> close(@PathVariable("warningId") long warningId,
                                                  @RequestBody Map<String, Object> body,
                                                  HttpServletRequest request) {
        WarningEventRow existing = warningService.requireWarning(warningId);
        dataScope.assertVisible(request, existing);
        String remark = str(body, "remark");
        int version = intOf(body.get("version"), 0);
        WarningEventRow row = warningService.close(warningId, remark, version);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", row.getStatus());
        data.put("version", row.getVersion());
        return ApiResponse.ok(data);
    }

    /**
     * §5.10 可解释风险预测：风险分 + 前 3 个贡献因子。
     *
     * <p>数据范围与预警列表同口径：SELF 只能查本人，CLASS 只能查本班。
     * 这里按 studentId 收敛而不是按 classId——风险评分是"某个学生"的属性，
     * 允许跨班查询等于给辅导员开一条按学号试探他人画像的通道。
     */
    @GetMapping("/risk/{studentId}")
    public ApiResponse<Map<String, Object>> risk(@PathVariable("studentId") long studentId,
                                                 HttpServletRequest request) {
        DataScope.Scope scope = dataScope.resolve(request);
        Long effective = scope.effectiveStudentId(studentId);
        if (effective == null || effective != studentId) {
            throw new BizException(ErrorCode.SCOPE_FORBIDDEN, "越权访问他人风险评分");
        }
        RiskAssessment assessment = riskPredictionService.assess(studentId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("studentId", assessment.studentId());
        // riskScore 为 null 表示不具备评估条件，不是 0 分；前端据此显示"数据不足"而不是"低风险"
        data.put("riskScore", assessment.riskScore());
        data.put("riskLevel", assessment.riskLevel());
        data.put("assessable", assessment.assessable());
        data.put("coverage", assessment.coverage());
        data.put("modelVersion", assessment.modelVersion());
        data.put("note", assessment.note());
        List<Map<String, Object>> factors = new ArrayList<>(assessment.factors().size());
        for (RiskFactor f : assessment.factors()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("feature", f.feature());
            m.put("label", f.label());
            m.put("value", f.value());
            m.put("baseline", f.baseline());
            m.put("deviation", f.deviation());
            m.put("contribution", f.contribution());
            m.put("weight", f.weight());
            factors.add(m);
        }
        data.put("factors", factors);
        return ApiResponse.ok(data);
    }

    private Map<String, Object> toBrief(WarningEventRow r) {
        Map<String, Object> m = new LinkedHashMap<>();
        // 显式回租户：前端要按租户分组展示，不该从 subjectId 反推（A-05）
        m.put("tenantId", r.getTenantId());
        m.put("warningId", r.getId());
        // 轨迹告警没有学生维度，这一位为 null；前端按 subjectType 分支
        m.put("subjectType", r.getSubjectType());
        m.put("subjectId", r.getSubjectId());
        m.put("studentId", r.getStudentId());
        m.put("studentName", r.getStudentName());
        m.put("className", r.getClassId() == null ? null : "班级" + r.getClassId());
        m.put("ruleCode", r.getRuleCode());
        m.put("level", r.getLevel());
        m.put("status", r.getStatus());
        m.put("occurredAt", r.getOccurredAt() == null ? null : FMT.format(r.getOccurredAt()));
        m.put("version", r.getVersion());
        m.put("detail", warningService.detailOf(r));
        return m;
    }

    private static String str(Map<String, Object> body, String key) {
        Object v = body.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static int intOf(Object v, int dft) {
        if (v == null) {
            return dft;
        }
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "version 必须为整数");
        }
    }

    private static LocalDateTime parseDateTime(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.trim(), FMT);
        } catch (Exception e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "nextFollowAt 格式应为 yyyy-MM-dd HH:mm:ss");
        }
    }
}
