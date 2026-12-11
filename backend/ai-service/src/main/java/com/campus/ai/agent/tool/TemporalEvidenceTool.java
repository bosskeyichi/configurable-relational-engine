package com.campus.ai.agent.tool;

import com.campus.ai.agent.AgentTool;
import com.campus.ai.agent.AgentTrace;
import com.campus.ai.evidence.TemporalQaService;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具：按时间窗取某主体的变化证据。
 *
 * <h3>为什么直接包 TemporalQaService 而不重写取证据逻辑</h3>
 * 那条链路（时间解析 → asOf 快照 → 窗口差集 → 证据时间线）已经验证过四态行为，
 * 包括「服务挂了记 DEGRADED 而不是 EMPTY」这个关键区分。编排层再写一遍，
 * 要么行为漂移，要么在编排层把 DEGRADED 误读成 EMPTY——那就变成了静默编造。
 *
 * <h3>可用性怎么判</h3>
 * 这里不探活图服务：探活的代价是一次往返，而 TemporalQaService 自己会在取图失败时
 * 返回 DEGRADED。所以 {@link #available()} 只看依赖注入是否成功；真正的不可用
 * 由 DEGRADED 状态在 {@link #execute} 里转成 {@link AgentTrace.Outcome#UNAVAILABLE}。
 */
@Component
public class TemporalEvidenceTool implements AgentTool {

    public static final String NAME = "temporal_evidence";

    private final TemporalQaService service;

    public TemporalEvidenceTool(TemporalQaService service) {
        this.service = service;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "查询某个主体在一段时间内的变化证据。参数 centerType/centerId/question 必填，"
                + "可选 now（ISO-8601 基准时刻）。返回四态之一与证据条目。";
    }

    @Override
    public Map<String, String> parameters() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("question", "带时间的自然语言问题，例如「最近7天有什么变化」");
        p.put("centerType", "主体类型，如 Student / Course / Club");
        p.put("centerId", "主体业务 id，如 20210001");
        p.put("now", "可选，基准时刻 ISO-8601；不填用服务当前时刻");
        return p;
    }

    @Override
    public boolean available() {
        return service != null;
    }

    @Override
    public ToolResult execute(Map<String, Object> arguments) {
        String question = str(arguments.get("question"));
        String centerType = str(arguments.get("centerType"));
        String centerId = str(arguments.get("centerId"));
        if (question == null || question.isBlank()) {
            return ToolResult.rejected("缺少 question");
        }
        if (centerType == null || centerType.isBlank() || centerId == null || centerId.isBlank()) {
            return ToolResult.rejected("缺少 centerType 或 centerId");
        }

        Instant now;
        try {
            String rawNow = str(arguments.get("now"));
            now = rawNow == null || rawNow.isBlank() ? Instant.now() : Instant.parse(rawNow);
        } catch (DateTimeParseException e) {
            return ToolResult.rejected("now 不是合法的 ISO-8601 时刻：" + arguments.get("now"));
        }

        TemporalQaService.Answer ans = service.ask(new TemporalQaService.Ask(question, centerType, centerId, now));

        // DEGRADED 必须转成 UNAVAILABLE：编排层据此知道「这轮缺证据是故障，不是没变化」。
        // 把 DEGRADED 当 OK 返回，模型会拿「窗口内无变化」的措辞去回答一个其实没查通的窗口。
        if (ans.mode() == TemporalQaService.Mode.DEGRADED) {
            return new ToolResult(false,
                    "降级：" + (ans.degradedReason() == null ? "取证据失败" : ans.degradedReason()),
                    AgentTrace.Outcome.UNAVAILABLE);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("mode=").append(ans.mode());
        sb.append(" timeRule=").append(ans.parsed() == null ? "-" : ans.parsed().ruleCode());
        sb.append(" window=").append(ans.from()).append("~").append(ans.to());
        sb.append(" evidenceCount=").append(ans.evidences() == null ? 0 : ans.evidences().size());
        if (ans.clarification() != null && !ans.clarification().isBlank()) {
            sb.append(" clarify=").append(ans.clarification());
        }
        if (ans.answer() != null && !ans.answer().isBlank()) {
            sb.append(" answer=").append(ans.answer());
        }
        if (ans.citations() != null && !ans.citations().isEmpty()) {
            sb.append(" citations=");
            List<Map<String, Object>> cs = ans.citations();
            for (int i = 0; i < Math.min(cs.size(), 4); i++) {
                Map<String, Object> c = cs.get(i);
                sb.append("[").append(c.get("refId")).append("]")
                        .append(c.get("subjectType")).append("/").append(c.get("subjectId"))
                        .append("@").append(c.get("at")).append(" ");
            }
        }
        return ToolResult.ok(sb.toString());
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
