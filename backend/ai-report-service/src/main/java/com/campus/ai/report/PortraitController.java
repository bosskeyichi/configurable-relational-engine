package com.campus.ai.controller;

import com.campus.ai.common.ApiResponse;
import com.campus.ai.common.BizException;
import com.campus.ai.common.ErrorCode;
import com.campus.ai.service.PortraitReportService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * §6.2 人才画像报告 {@code POST /api/ai/portrait/{studentId}}。
 *
 * <p>数据范围（ADR-06 L3）：STUDENT 只能查自己（{@code X-User-Scope=SELF}），越权 403/30002。</p>
 */
@RestController
@RequestMapping("/api/ai")
public class PortraitController {

    private final PortraitReportService service;

    public PortraitController(PortraitReportService service) {
        this.service = service;
    }

    @PostMapping("/portrait/{studentId}")
    public Map<String, Object> portrait(@PathVariable("studentId") long studentId,
                                        jakarta.servlet.http.HttpServletRequest request) {
        String scope = request.getHeader("X-User-Scope");
        if (scope != null && scope.toUpperCase().startsWith("SELF")) {
            long uid = parseLong(request.getHeader("X-User-Id"));
            if (uid != studentId) {
                throw new BizException(ErrorCode.SCOPE_FORBIDDEN, "学生仅可查看本人画像报告");
            }
        }
        Map<String, Object> data = service.generate(studentId);
        return ApiResponse.okDataAsOf(data, String.valueOf(data.get("dataAsOf")));
    }

    private static long parseLong(String v) {
        try {
            return v == null ? 0L : Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
