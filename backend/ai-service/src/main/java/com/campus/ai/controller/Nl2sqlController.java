package com.campus.ai.controller;

import com.campus.ai.common.ApiResponse;
import com.campus.ai.common.BizException;
import com.campus.ai.common.ErrorCode;
import com.campus.ai.nl2sql.Nl2sqlService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * §6.1 NL2SQL {@code POST /api/ai/nl2sql}（权限点 {@code ai:nl2sql:use}）。
 *
 * <p>四层校验的失败码由 {@link Nl2sqlService} 抛出：60002（L1/L2/L3 拒绝）、
 * 60003（L4 超时或无可用模型）、60001（Ollama 不可用）。</p>
 */
@RestController
@RequestMapping("/api/ai")
public class Nl2sqlController {

    private final Nl2sqlService service;

    public Nl2sqlController(Nl2sqlService service) {
        this.service = service;
    }

    @PostMapping("/nl2sql")
    public Map<String, Object> nl2sql(@RequestBody Map<String, Object> body,
                                      jakarta.servlet.http.HttpServletRequest request) {
        Object q = body.get("question");
        if (q == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "question 必填");
        }
        Integer maxRows = body.get("maxRows") == null ? null : toInt(body.get("maxRows"));
        long userId = toLong(request.getHeader("X-User-Id"));
        Map<String, Object> data = service.query(userId, String.valueOf(q), maxRows);
        return ApiResponse.ok(data);
    }

    private static Integer toInt(Object v) {
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "maxRows 必须为整数");
        }
    }

    private static long toLong(String v) {
        try {
            return v == null ? 0L : Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
