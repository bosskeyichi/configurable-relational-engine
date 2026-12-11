package com.campus.ai.agent;

import java.util.Map;

/**
 * 一个可被 Agent 调用的工具。
 *
 * <h3>为什么工具要自带 available()</h3>
 * 「服务没起」和「服务起了但这次调用失败」是两件事：前者要直接走降级、不要浪费一次模型往返；
 * 后者要把错误回喂模型让它换法子。把可用性判断放到工具自己身上，编排层就不用为每个工具
 * 写一段 if 判断，也不会出现「新加工具忘了加可用性检查」这种漏。
 *
 * <h3>为什么输入输出都是 Map</h3>
 * 工具参数来自模型生成的 JSON，字段名由模型给；用强类型 DTO 要在解析失败时抛异常，
 * 而模型给错字段是常态，不该让整轮编排挂掉。参数校验放在 {@link #execute} 内部，
 * 以 {@link AgentTrace.Outcome#REJECTED} 表达「这次调用不合法」。
 */
public interface AgentTool {

    /** 工具名，模型在 action 里必须原样写这个字符串。 */
    String name();

    /** 给模型看的用途说明，一句话。写太长会挤占小模型的上下文，且它记不住。 */
    String description();

    /** 参数名到说明。编排层把它渲染进系统提示，让模型知道能填什么。 */
    Map<String, String> parameters();

    /** 服务当前是否可用。false 时编排层直接记 UNAVAILABLE，不调 {@link #execute}。 */
    boolean available();

    /**
     * 执行一次调用。
     *
     * @param arguments 模型给的参数，可能缺字段、可能多字段
     * @return 执行结果；{@code ok=false} 表示这次调用被拒绝或失败，{@code observation} 说明原因
     */
    ToolResult execute(Map<String, Object> arguments);

    /**
     * 一次执行的结果。
     *
     * @param ok          是否成功
     * @param observation 给模型看的观察结果摘要，也是写进轨迹的原文
     * @param outcome     结局分类，决定轨迹里记 OK 还是 REJECTED
     */
    record ToolResult(boolean ok, String observation, AgentTrace.Outcome outcome) {

        public static ToolResult ok(String observation) {
            return new ToolResult(true, observation, AgentTrace.Outcome.OK);
        }

        public static ToolResult rejected(String observation) {
            return new ToolResult(false, observation, AgentTrace.Outcome.REJECTED);
        }
    }
}
