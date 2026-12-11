package com.campus.ai.agent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次 ReAct 编排的完整轨迹，可序列化、可回放。
 *
 * <h3>为什么不把模型输出直接当结论</h3>
 * 小模型（7B/3B）在没有工具契约约束时会「编一个看起来合理的答案」，包括编出不存在的
 * 主体 id、编出没查过的时间窗。这类输出表面上和真答案无差别，靠读文本分辨不出来。
 * 所以本类记录的是「模型说了要调什么 → 实际调了什么 → 服务返回了什么」三段，
 * 每段都留原始值：模型的选择可以错，但错在哪里必须能查。
 *
 * <h3>回放的含义</h3>
 * 回放不是重新跑一遍模型（同一 prompt 两次采样可能不同），而是把这个步列表重新读一遍，
 * 用 {@link #observations()} 复现每一步的输入输出。想让回放变成真正可重跑，
 * 需要固定 seed 与温度 0；当前模型路由没暴露这个开关，见实现报告的「未验证」。
 */
public final class AgentTrace {

    /** 模型请求结束的动作名。它不是工具，见 {@link #usedTools()}。 */
    public static final String FINISH = "finish";

    /** 一次工具调用的结局。 */
    public enum Outcome {
        /** 工具正常返回。 */
        OK,
        /** 工具不可用（服务没起、超时、模型不可用），走了降级分支。 */
        UNAVAILABLE,
        /** 工具可用但拒绝了这次调用（参数不合法、问句不满足前置条件）。 */
        REJECTED,
        /** 模型请求了一个不存在的工具。 */
        UNKNOWN_TOOL
    }

    /**
     * 一步。
     *
     * @param index       从 1 开始的步序号
     * @param thought     模型给出的推理文本；模型没给时是空串，不补写
     * @param action      模型请求的工具名；没有请求时是 {@code finish}
     * @param arguments   模型给出的参数（原样保留，不做纠正）
     * @param observation 工具实际返回的内容摘要
     * @param outcome     本次调用结局
     * @param elapsedMs   本步耗时
     */
    public record Step(int index, String thought, String action, Map<String, Object> arguments,
                       String observation, Outcome outcome, long elapsedMs) {

        public Step {
            arguments = arguments == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(arguments));
            thought = thought == null ? "" : thought;
            observation = observation == null ? "" : observation;
        }

        /** 该步是否走了降级分支。 */
        public boolean degraded() {
            return outcome == Outcome.UNAVAILABLE;
        }
    }

    private final String question;
    private final Instant startedAt;
    private final List<Step> steps = new ArrayList<>();
    private String finalAnswer;
    private String degradedReason;
    private boolean answered;

    public AgentTrace(String question, Instant startedAt) {
        this.question = question;
        this.startedAt = startedAt;
    }

    public void addStep(Step step) {
        steps.add(step);
    }

    /**
     * 定稿。
     *
     * @param finalAnswer    最终回答；没答出来时为 null
     * @param degradedReason 降级原因；没有降级时为 null
     */
    public void finish(String finalAnswer, String degradedReason) {
        this.finalAnswer = finalAnswer;
        this.degradedReason = degradedReason;
        this.answered = finalAnswer != null && !finalAnswer.isBlank();
    }

    public String question() {
        return question;
    }

    public Instant startedAt() {
        return startedAt;
    }

    public List<Step> steps() {
        return Collections.unmodifiableList(steps);
    }

    public String finalAnswer() {
        return finalAnswer;
    }

    public String degradedReason() {
        return degradedReason;
    }

    public boolean answered() {
        return answered;
    }

    /** 本次编排里是否出现过降级步。有降级就不能声称「完整回答」。 */
    public boolean anyDegraded() {
        return degradedReason != null || steps.stream().anyMatch(Step::degraded);
    }

    /**
     * 成功调用过的工具名，按首次出现顺序。
     *
     * <p>排除 {@code finish}：它不是一个工具，而是模型请求结束。把它算进"用过的工具"会让
     * "本次是否真的查过东西"这个判断失真——只看名字列表的话，一次"没查就收尾"也会显示
     * 用过一个叫 finish 的"工具"。
     */
    public List<String> usedTools() {
        List<String> out = new ArrayList<>();
        for (Step s : steps) {
            if (s.outcome() == Outcome.OK && !FINISH.equals(s.action()) && !out.contains(s.action())) {
                out.add(s.action());
            }
        }
        return out;
    }

    /** 回放视图：只含可复原执行过程所需的字段，不含模型推理原文之外的任何加工。 */
    public Map<String, Object> toReplayView() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("question", question);
        out.put("startedAt", startedAt == null ? null : startedAt.toString());
        out.put("answered", answered);
        out.put("degraded", anyDegraded());
        out.put("degradedReason", degradedReason);
        out.put("usedTools", usedTools());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Step s : steps) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("index", s.index());
            row.put("thought", s.thought());
            row.put("action", s.action());
            row.put("arguments", s.arguments());
            row.put("observation", s.observation());
            row.put("outcome", s.outcome().name());
            row.put("elapsedMs", s.elapsedMs());
            rows.add(row);
        }
        out.put("steps", rows);
        out.put("finalAnswer", finalAnswer);
        return out;
    }
}
