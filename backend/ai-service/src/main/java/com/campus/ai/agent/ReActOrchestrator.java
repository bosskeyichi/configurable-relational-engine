package com.campus.ai.agent;

import com.campus.ai.llm.ModelRouter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 小模型 ReAct 编排：模型只负责「选工具、填参数」，结论由工具产出。
 *
 * <h3>为什么不让模型直接给答案</h3>
 * 7B/3B 级模型对校园实体（学号、课程号、时间窗）没有可靠记忆，直接生成答案时会编造 id 与数值，
 * 且编得很像真的。本编排把模型压缩成一个「决策器」：它每一步只能从注册表里挑一个工具、
 * 填一组参数；答案由工具返回的事实拼装。模型说错了，错在轨迹里能看见；模型没调工具就想收尾，
 * 直接判 {@link #finish} 不放行。
 *
 * <h3>为什么要有步数上限</h3>
 * 小模型容易在两个工具之间来回打转（「再查一次确认」）。不设上限会一直烧模型配额，
 * 而且每多一步就多一次幻觉机会。超限时按已有证据收尾，并在轨迹里标 {@code max-steps}。
 *
 * <h3>为什么工具不可用时不重试</h3>
 * 不可用通常是服务没起或模型网关断了，重试只会把延迟叠上去。这类情况记 UNAVAILABLE
 * 并把原因带进 {@link AgentTrace#degradedReason()}，让调用方看得见「这轮降级了」，
 * 而不是拿一份缺证据的回答当完整的。
 */
@Service
public class ReActOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(ReActOrchestrator.class);

    /** 默认步数上限。4 步够覆盖「查主体 → 查时间窗 → 取证据 → 收尾」，再多是打转。 */
    static final int DEFAULT_MAX_STEPS = 4;

    /** 观察结果回喂模型时的截断长度。小模型上下文有限，喂整段会让前面的工具说明被挤掉。 */
    static final int OBSERVATION_LIMIT = 600;

    private final ModelRouter modelRouter;
    private final Map<String, AgentTool> registry = new LinkedHashMap<>();

    public ReActOrchestrator(ModelRouter modelRouter, List<AgentTool> tools) {
        this.modelRouter = modelRouter;
        // 按 name 排序，保证同一个注册表在两次启动里提示词顺序一致；
        // 顺序不稳定会让模型的选择在小样本上漂移，排查时无法区分是改动导致还是漂移导致。
        List<AgentTool> sorted = new ArrayList<>(tools);
        sorted.sort((a, b) -> a.name().compareTo(b.name()));
        for (AgentTool t : sorted) {
            registry.put(t.name(), t);
        }
    }

    /** 注册表快照，供 controller 暴露能力清单。 */
    public Map<String, AgentTool> tools() {
        return Map.copyOf(registry);
    }

    /**
     * 跑一轮编排。
     *
     * @param question 用户问句
     * @param now      基准时刻，显式传入（不读系统时钟，否则单测跨天会变红）
     * @param maxSteps 步数上限；null 用 {@link #DEFAULT_MAX_STEPS}
     */
    public AgentTrace run(String question, Instant now, Integer maxSteps) {
        int limit = maxSteps == null || maxSteps <= 0 ? DEFAULT_MAX_STEPS : Math.min(maxSteps, DEFAULT_MAX_STEPS);
        AgentTrace trace = new AgentTrace(question, now);

        // 开局就把不可用的工具挑出来。这一步先于模型调用，是为了让「工具全不可用」的情况
        // 一次模型都不烧就能返回降级，而不是让模型白挑四轮。
        List<String> unavailable = registry.values().stream()
                .filter(t -> !safeAvailable(t))
                .map(AgentTool::name)
                .toList();

        if (unavailable.size() == registry.size() && !registry.isEmpty()) {
            trace.finish(null, "全部工具不可用：" + String.join(", ", unavailable));
            return trace;
        }

        String systemPrompt = buildSystemPrompt();
        StringBuilder scratch = new StringBuilder();
        scratch.append("问题：").append(question).append("\n");

        AgentTrace.Outcome lastFailure = null;
        for (int i = 1; i <= limit; i++) {
            long t0 = System.nanoTime();
            String raw;
            try {
                raw = modelRouter.chat(systemPrompt, scratch.toString()).getContent();
            } catch (ModelRouter.LlmException e) {
                // 模型本身不可用：不编答案，记降级。
                long ms = (System.nanoTime() - t0) / 1_000_000;
                trace.addStep(new AgentTrace.Step(i, "", "chat",
                        Map.of("model", e.getModel() == null ? "" : e.getModel()),
                        "模型调用失败：" + e.getMessage(), AgentTrace.Outcome.UNAVAILABLE, ms));
                trace.finish(null, "模型不可用：" + e.getMessage());
                return trace;
            }

            Decision d = parseDecision(raw);
            long ms = (System.nanoTime() - t0) / 1_000_000;

            if (d.finish) {
                // 模型想收尾。允许它收尾的唯一条件是本次已经调通过至少一个工具；
                // 否则就是「没查就答」，按拒答处理，不把它的措辞当结论。
                if (trace.usedTools().isEmpty()) {
                    trace.addStep(new AgentTrace.Step(i, d.thought, "finish", Map.of(),
                            "拒绝收尾：本次没有任何工具调用成功，不把模型的自述当结论",
                            AgentTrace.Outcome.REJECTED, ms));
                    trace.finish(null, "模型未调用任何工具即想作答，按无证据处理");
                    return trace;
                }
                trace.addStep(new AgentTrace.Step(i, d.thought, "finish", Map.of(),
                        "收尾", AgentTrace.Outcome.OK, ms));
                trace.finish(d.answer, null);
                return trace;
            }

            AgentTool tool = d.action == null ? null : registry.get(d.action);
            if (tool == null) {
                trace.addStep(new AgentTrace.Step(i, d.thought, d.action == null ? "" : d.action, d.arguments,
                        "未知工具：" + d.action + "；可选：" + String.join(", ", registry.keySet()),
                        AgentTrace.Outcome.UNKNOWN_TOOL, ms));
                scratch.append("第").append(i).append("步：工具 ").append(d.action)
                        .append(" 不存在。可选工具：").append(String.join(", ", registry.keySet())).append("\n");
                continue;
            }

            if (!safeAvailable(tool)) {
                trace.addStep(new AgentTrace.Step(i, d.thought, tool.name(), d.arguments,
                        "工具不可用", AgentTrace.Outcome.UNAVAILABLE, ms));
                scratch.append("第").append(i).append("步：").append(tool.name()).append(" 不可用。\n");
                lastFailure = AgentTrace.Outcome.UNAVAILABLE;
                continue;
            }

            long t1 = System.nanoTime();
            AgentTool.ToolResult result;
            try {
                result = tool.execute(d.arguments);
            } catch (RuntimeException e) {
                // 工具内部异常：当成这次调用失败，回喂错误让模型换法子（或换工具）。
                result = new AgentTool.ToolResult(false, "工具执行异常：" + e.getMessage(),
                        AgentTrace.Outcome.UNAVAILABLE);
            }
            long execMs = (System.nanoTime() - t1) / 1_000_000;

            trace.addStep(new AgentTrace.Step(i, d.thought, tool.name(), d.arguments,
                    truncate(result.observation()), result.outcome(), execMs));
            if (!result.ok()) {
                lastFailure = result.outcome();
            }
            scratch.append("第").append(i).append("步：调用 ").append(tool.name())
                    .append(" 参数 ").append(d.arguments)
                    .append(" -> ").append(truncate(result.observation())).append("\n");
        }

        // 步数用尽：有成功调用就按已有证据返回模型最后一轮的措辞，没有就判降级。
        if (!trace.usedTools().isEmpty()) {
            trace.finish(null, "达到步数上限 " + limit + "，已用工具："
                    + String.join(", ", trace.usedTools()) + "；未得到收尾结论");
        } else {
            trace.finish(null, lastFailure == AgentTrace.Outcome.UNAVAILABLE
                    ? "达到步数上限且工具不可用" : "达到步数上限且没有可引用的工具结果");
        }
        return trace;
    }

    /** available() 不允许把编排带崩：工具实现写错时按不可用处理。 */
    private static boolean safeAvailable(AgentTool t) {
        try {
            return t.available();
        } catch (RuntimeException e) {
            log.warn("工具 {} 的 available() 抛异常，按不可用处理：{}", t.name(), e.getMessage());
            return false;
        }
    }

    static String truncate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= OBSERVATION_LIMIT ? s : s.substring(0, OBSERVATION_LIMIT) + "…(截断)";
    }

    /**
     * 系统提示。
     *
     * <p>要求模型每轮只输出一行 JSON，是为了让解析稳定：小模型在自由文本里夹带 JSON 时，
     * 引号与换行经常不闭合。限制成单行 JSON 后，解析失败就是明确的格式错误，可以回喂重试，
     * 而不是靠正则去猜它想说什么。
     */
    String buildSystemPrompt() {
        StringBuilder sb = new StringBuilder();
        sb.append("你是一个校园关系图谱的查询编排器。你只能通过调用下面的工具来获取事实，")
                .append("不允许凭记忆作答。每次回复只输出一行 JSON，不要输出其它内容。\n");
        sb.append("可用工具：\n");
        for (AgentTool t : registry.values()) {
            sb.append("- ").append(t.name()).append("：").append(t.description());
            if (!t.parameters().isEmpty()) {
                sb.append(" 参数：");
                List<String> parts = new ArrayList<>();
                t.parameters().forEach((k, v) -> parts.add(k + "(" + v + ")"));
                sb.append(String.join("，", parts));
            }
            if (!safeAvailable(t)) {
                sb.append("  [当前不可用]");
            }
            sb.append("\n");
        }
        sb.append("输出格式二选一：\n");
        sb.append("1) 调用工具：{\"thought\":\"为什么调这个\",\"action\":\"工具名\",\"arguments\":{...}}\n");
        sb.append("2) 收尾作答：{\"thought\":\"...\",\"action\":\"finish\",\"answer\":\"基于工具结果的中文回答\"}\n");
        sb.append("收尾前必须至少成功调用过一个工具；没有工具结果时不要编答案。\n");
        return sb.toString();
    }

    /** 解析模型的一行 JSON。解析不出时返回一个 action 为 null 的决策，让主循环记 UNKNOWN_TOOL。 */
    static Decision parseDecision(String raw) {
        if (raw == null || raw.isBlank()) {
            return new Decision(true, false, "", null, Map.of(), "");
        }
        String s = raw.trim();
        int l = s.indexOf('{');
        int r = s.lastIndexOf('}');
        if (l < 0 || r <= l) {
            return new Decision(true, false, "", null, Map.of(), "");
        }
        String json = s.substring(l, r + 1);
        Map<String, Object> obj;
        try {
            obj = MiniJson.parseObject(json);
        } catch (RuntimeException e) {
            return new Decision(true, false, "", null, Map.of(), "");
        }
        String thought = str(obj.get("thought"));
        String action = str(obj.get("action"));
        boolean finish = "finish".equalsIgnoreCase(action == null ? "" : action.trim());
        Map<String, Object> args = Map.of();
        Object rawArgs = obj.get("arguments");
        if (rawArgs instanceof Map) {
            Map<String, Object> m = new LinkedHashMap<>();
            ((Map<?, ?>) rawArgs).forEach((k, v) -> m.put(String.valueOf(k), v));
            args = m;
        }
        String answer = str(obj.get("answer"));
        return new Decision(false, finish, thought, action, args, answer);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    /** 一次模型决策的解析结果。 */
    record Decision(boolean malformed, boolean finish, String thought, String action,
                    Map<String, Object> arguments, String answer) {
    }
}
