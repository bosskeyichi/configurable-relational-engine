package com.campus.ai.controller;

import com.campus.ai.common.ApiResponse;
import com.campus.ai.common.BizException;
import com.campus.ai.common.ErrorCode;
import com.campus.ai.service.WeeklyReportService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * §6.4 校园活跃度周报 {@code POST /api/ai/weekly-report}（权限点 {@code ai:report:weekly}，仅 ADMIN）。
 */
@RestController
@RequestMapping("/api/ai")
public class WeeklyReportController {

    private final WeeklyReportService service;

    public WeeklyReportController(WeeklyReportService service) {
        this.service = service;
    }

    @PostMapping("/weekly-report")
    public Map<String, Object> weekly(@RequestBody(required = false) Map<String, Object> body,
                                      jakarta.servlet.http.HttpServletRequest request) {
        String roles = request.getHeader("X-User-Roles");
        if (roles != null && !roles.toUpperCase().contains("ADMIN")) {
            throw new BizException(ErrorCode.ROLE_FORBIDDEN, "周报仅管理员可生成");
        }
        Map<String, Object> b = body == null ? Map.of() : body;
        String weekStart = b.get("weekStart") == null ? null : String.valueOf(b.get("weekStart"));
        String scope = b.get("scope") == null ? "ALL" : String.valueOf(b.get("scope"));
        Map<String, Object> data = service.generate(weekStart, scope);
        return ApiResponse.okDataAsOf(data, String.valueOf(data.get("dataAsOf")));
    }
}
