package com.campus.ai.controller;

import com.campus.ai.common.ApiResponse;
import com.campus.ai.common.BizException;
import com.campus.ai.common.ErrorCode;
import com.campus.ai.service.ModerationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * §6.3 内容审核 {@code POST /api/ai/moderate}（ADR-13：default STATIC_WORDS，LLM 仅管理员手动）。
 */
@RestController
@RequestMapping("/api/ai")
public class ModerationController {

    private final ModerationService service;

    public ModerationController(ModerationService service) {
        this.service = service;
    }

    @PostMapping("/moderate")
    public Map<String, Object> moderate(@RequestBody Map<String, Object> body,
                                        jakarta.servlet.http.HttpServletRequest request) {
        Object text = body.get("text");
        if (text == null || String.valueOf(text).isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "text 必填");
        }
        String scene = body.get("scene") == null ? "OTHER" : String.valueOf(body.get("scene"));
        String engine = body.get("engine") == null ? "STATIC_WORDS" : String.valueOf(body.get("engine"));
        if ("LLM".equalsIgnoreCase(engine)) {
            String roles = request.getHeader("X-User-Roles");
            if (roles == null || !roles.toUpperCase().contains("ADMIN")) {
                throw new BizException(ErrorCode.ROLE_FORBIDDEN, "LLM 审核仅管理员可手动触发");
            }
        }
        long uid = parseLong(request.getHeader("X-User-Id"));
        return ApiResponse.ok(service.moderate(uid, String.valueOf(text), scene, engine));
    }

    private static long parseLong(String v) {
        try {
            return v == null ? 0L : Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
