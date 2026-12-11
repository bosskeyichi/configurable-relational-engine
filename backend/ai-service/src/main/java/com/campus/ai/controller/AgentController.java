package com.campus.ai.controller;

import com.campus.ai.agent.AgentTool;
import com.campus.ai.agent.AgentTrace;
import com.campus.ai.agent.ReActOrchestrator;
import com.campus.ai.common.BizException;
import com.campus.ai.common.ErrorCode;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Agent 编排入口 {@code POST /api/ai/agent}。
 *
 * <h3>为什么响应把轨迹一起返回</h3>
 * 编排层的产出不是一个答案字符串，而是「怎么走到这个答案」的过程。前端要能展示
 * 每一步调了什么工具、拿到什么，用户才能判断这个答案是不是建立在他关心的那段时间上。
 * 只回 answer 会让整个编排退化成又一个黑箱。
 *
 * <h3>为什么降级也走 200</h3>
 * 与 temporal-qa 同一口径：降级是业务状态，不是错误。用错误码表达会逼前端从错误分支
 * 里取 degradedReason 和已完成的步骤，而那些恰恰是用户最该看到的东西。
 */
@RestController
@RequestMapping("/api/ai")
public class AgentController {

    /** 问句长度上限，与 API 契约 §6.1 一致。 */
    static final int MAX_QUESTION_LENGTH = 200;

    private final ReActOrchestrator orchestrator;

    public AgentController(ReActOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    /** 能力清单：哪些工具注册了、各自当前是否可用。给前端做提示用。 */
    @GetMapping("/agent/tools")
    public Map<String, Object> tools() {
        List<Map<String, Object>> rows = new ArrayList<>();
        orchestrator.tools().forEach((name, tool) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", name);
            row.put("description", tool.description());
            row.put("parameters", tool.parameters());
            boolean ok;
            try {
                ok = tool.available();
            } catch (RuntimeException e) {
                ok = false;
            }
            row.put("available", ok);
            rows.add(row);
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tools", rows);
        out.put("count", rows.size());
        return out;
    }

    @PostMapping("/agent")
    public Map<String, Object> run(@RequestBody Map<String, Object> body) {
        String question = str(body.get("question"));
        if (question == null || question.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "question 必填");
        }
        if (question.length() > MAX_QUESTION_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID, "question 超过 " + MAX_QUESTION_LENGTH + " 字");
        }
        Instant now;
        try {
            String rawNow = str(body.get("now"));
            now = rawNow == null || rawNow.isBlank() ? Instant.now() : Instant.parse(rawNow);
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "now 不是合法的 ISO-8601 时刻");
        }
        Integer maxSteps = null;
        Object rawSteps = body.get("maxSteps");
        if (rawSteps != null) {
            try {
                maxSteps = Integer.parseInt(String.valueOf(rawSteps));
            } catch (NumberFormatException e) {
                throw new BizException(ErrorCode.PARAM_INVALID, "maxSteps 不是整数");
            }
        }

        AgentTrace trace = orchestrator.run(question, now, maxSteps);
        Map<String, Object> out = new LinkedHashMap<>(trace.toReplayView());
        // 额外给一个 answered/degraded 的显式标记，方便前端不必解析 steps 就能分支。
        out.put("answered", trace.answered());
        out.put("degraded", trace.anyDegraded());
        return out;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
