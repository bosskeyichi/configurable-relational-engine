package com.campus.ai.controller;

import com.campus.ai.common.ApiResponse;
import com.campus.ai.common.BizException;
import com.campus.ai.common.ErrorCode;
import com.campus.ai.evidence.TemporalQaService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

/**
 * 端到端时序问答 {@code POST /api/ai/temporal-qa}（§104 E2-4，MEMORY §115 遗留项补建）。
 *
 * <p>入参：{@code question}（必填，带时间的自然语言问题）、{@code centerType} / {@code centerId}（证据主体）。
 * 出参保持 {@code ApiResponse} 外壳，{@code data} 里 mode / answer / citations 三段齐全。
 *
 * <p>三种"没有正常答案"的情况都走 200：澄清（需要用户补时间）、降级（服务或模型不可用）、
 * 窗口内无证据。它们都是<b>业务状态</b>，用错误码表达会逼前端从错误分支里取澄清问题，
 * 而"用户该补什么"根本不是一个错误。
 */
@RestController
@RequestMapping("/api/ai")
public class TemporalQaController {

    /** 问句长度上限，沿用 API 契约 §6.1 的 200 字。 */
    static final int MAX_QUESTION_LENGTH = 200;

    private final TemporalQaService service;

    public TemporalQaController(TemporalQaService service) {
        this.service = service;
    }

    @PostMapping("/temporal-qa")
    public Map<String, Object> ask(@RequestBody Map<String, Object> body) {
        String question = str(body.get("question"));
        if (question == null || question.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "question 必填");
        }
        if (question.length() > MAX_QUESTION_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID, "question 超过 " + MAX_QUESTION_LENGTH + " 字");
        }
        String centerType = str(body.get("centerType"));
        String centerId = str(body.get("centerId"));
        TemporalQaService.Answer answer = service.ask(
                new TemporalQaService.Ask(question, centerType, centerId, Instant.now()));
        return ApiResponse.ok(answer.toView());
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}
