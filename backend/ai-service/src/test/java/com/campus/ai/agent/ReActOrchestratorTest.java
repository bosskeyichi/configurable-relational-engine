package com.campus.ai.agent;

import com.campus.ai.llm.ModelRouter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ReAct 编排的口径测试。
 *
 * <h3>这里的「真实调用路径」指什么</h3>
 * 模型是桩（真跑 Ollama 会让单测依赖本地服务，跨机器必红），但**工具是真实实现**：
 * 每个用例里的 AgentTool 都有真实的状态，execute 会真的被调用、真的改状态、真的返回。
 * 被 mock 的只有 modelRouter.chat 这一层——它代表「外部模型说什么」，本来就不该由
 * 单测决定。断言检查的是编排层对模型输出与工具结果的处理，不是模型的能力。
 */
class ReActOrchestratorTest {

    private static final Instant NOW = Instant.parse("2026-12-05T06:00:00Z");

    /** 可编排的模型桩：按脚本依次吐出预设回复，脚本用完后重复最后一条。 */
    private static final class ScriptedModel extends ModelRouter {
        private final List<String> script = new ArrayList<>();
        private final AtomicInteger calls = new AtomicInteger();
        private boolean down;

        ScriptedModel() {
            // ModelRouter 构造时读并发上限来建信号量，传 null 会在构造里就 NPE。
            // 这里给一个最小可用的配置对象，只设它真正读到的那一项。
            super(props(), null);
        }

        private static com.campus.ai.config.AiProperties props() {
            com.campus.ai.config.AiProperties p = new com.campus.ai.config.AiProperties();
            p.setConcurrencyLimit(1);
            p.setQueueLimit(1);
            return p;
        }

        ScriptedModel script(String... lines) {
            script.addAll(List.of(lines));
            return this;
        }

        ScriptedModel down() {
            this.down = true;
            return this;
        }

        int calls() {
            return calls.get();
        }

        @Override
        public LlmResult chat(String system, String user) {
            if (down) {
                throw new LlmException("qwen2.5:7b", true, "Ollama 不可达");
            }
            int i = calls.getAndIncrement();
            String line = script.isEmpty() ? "{\"action\":\"finish\",\"answer\":\"无可答\"}"
                    : script.get(Math.min(i, script.size() - 1));
            return new LlmResult(line, "stub-model", false);
        }
    }

    /** 真实工具：有状态，execute 真的跑，成功一次 count 加一。 */
    private static final class CountingTool implements AgentTool {
        private final String name;
        private final boolean up;
        private final String observation;
        int count;
        Map<String, Object> lastArgs;

        CountingTool(String name, boolean up, String observation) {
            this.name = name;
            this.up = up;
            this.observation = observation;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String description() {
            return "测试工具 " + name;
        }

        @Override
        public Map<String, String> parameters() {
            Map<String, String> p = new LinkedHashMap<>();
            p.put("centerId", "主体 id");
            return p;
        }

        @Override
        public boolean available() {
            return up;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments) {
            count++;
            lastArgs = arguments;
            return ToolResult.ok(observation);
        }
    }

    // ---------------------------------------------------------------- 正常路径

    @Test
    @DisplayName("调工具→收尾：轨迹按 thought/action/observation 记录，最终答案来自模型且工具真的跑过")
    void toolThenFinish() {
        ScriptedModel model = new ScriptedModel().script(
                "{\"thought\":\"先查这个学生的证据\",\"action\":\"temporal_evidence\","
                        + "\"arguments\":{\"centerId\":\"20210001\"}}",
                "{\"thought\":\"有证据了\",\"action\":\"finish\",\"answer\":\"该生在窗口内新增 1 条社团关系\"}");
        CountingTool tool = new CountingTool("temporal_evidence", true, "evidenceCount=1 [E1]Club/20210001");

        AgentTrace trace = new ReActOrchestrator(model, List.of(tool)).run("最近7天这个学生有什么变化", NOW, null);

        assertEquals(2, trace.steps().size(), "一步调工具，一步收尾");
        assertEquals(AgentTrace.Outcome.OK, trace.steps().get(0).outcome());
        assertEquals("temporal_evidence", trace.steps().get(0).action());
        assertTrue(trace.steps().get(0).observation().contains("evidenceCount=1"));
        assertEquals(1, tool.count, "工具必须真的被调用一次");
        assertEquals("20210001", tool.lastArgs.get("centerId"), "参数原样传给工具");
        assertEquals("finish", trace.steps().get(1).action());
        assertTrue(trace.answered());
        assertFalse(trace.anyDegraded());
        assertEquals(List.of("temporal_evidence"), trace.usedTools());
    }

    @Test
    @DisplayName("未调工具就想收尾：拒绝，答案置空，不把模型自述当结论")
    void finishWithoutToolIsRejected() {
        ScriptedModel model = new ScriptedModel().script(
                "{\"thought\":\"我知道答案\",\"action\":\"finish\",\"answer\":\"该生没有变化\"}");
        CountingTool tool = new CountingTool("temporal_evidence", true, "evidenceCount=0");

        AgentTrace trace = new ReActOrchestrator(model, List.of(tool)).run("最近7天有什么变化", NOW, null);

        assertEquals(AgentTrace.Outcome.REJECTED, trace.steps().get(0).outcome());
        assertFalse(trace.answered(), "没调工具就不该有答案");
        assertNull(trace.finalAnswer());
        assertEquals(0, tool.count, "工具不该被调用");
        assertNotNull(trace.degradedReason());
        assertTrue(trace.degradedReason().contains("未调用任何工具"));
    }

    @Test
    @DisplayName("未知工具：记 UNKNOWN_TOOL 并把可选清单写回上下文，下一轮仍可继续")
    void unknownToolThenRecover() {
        ScriptedModel model = new ScriptedModel().script(
                "{\"thought\":\"试试不存在的\",\"action\":\"no_such_tool\",\"arguments\":{}}",
                "{\"thought\":\"换一个\",\"action\":\"graph_neighbors\",\"arguments\":{\"centerId\":\"1\"}}",
                "{\"thought\":\"可以答了\",\"action\":\"finish\",\"answer\":\"该生有 3 个邻居\"}");
        CountingTool tool = new CountingTool("graph_neighbors", true, "nodeCount=3");

        AgentTrace trace = new ReActOrchestrator(model, List.of(tool)).run("这个学生和谁有关系", NOW, 3);

        assertEquals(AgentTrace.Outcome.UNKNOWN_TOOL, trace.steps().get(0).outcome());
        assertTrue(trace.steps().get(0).observation().contains("graph_neighbors"), "错误观察里要给出可选工具");
        assertEquals(1, tool.count);
        assertEquals(3, trace.steps().size());
        assertTrue(trace.answered());
    }

    // ---------------------------------------------------------------- 降级路径

    @Test
    @DisplayName("工具不可用：记 UNAVAILABLE 并带原因，不重试、不编答案")
    void unavailableToolDegrades() {
        ScriptedModel model = new ScriptedModel().script(
                "{\"thought\":\"查证据\",\"action\":\"temporal_evidence\",\"arguments\":{\"centerId\":\"1\"}}",
                "{\"thought\":\"再试\",\"action\":\"temporal_evidence\",\"arguments\":{\"centerId\":\"1\"}}");
        CountingTool down = new CountingTool("temporal_evidence", false, "不该被调用");
        // 必须还有另一个可用工具：全部不可用会走「一次模型都不烧」的短路分支，
        // 那条分支由 allToolsDownSkipsModel 单独覆盖。这里要测的是「部分不可用时逐步降级」。
        CountingTool up = new CountingTool("graph_neighbors", true, "nodeCount=2");

        AgentTrace trace = new ReActOrchestrator(model, List.of(down, up)).run("最近7天有什么变化", NOW, 2);

        assertEquals(0, down.count, "不可用的工具不该被调用");
        assertEquals(AgentTrace.Outcome.UNAVAILABLE, trace.steps().get(0).outcome());
        assertTrue(trace.anyDegraded());
        assertFalse(trace.answered());
        assertNotNull(trace.degradedReason());
        assertTrue(trace.degradedReason().contains("上限"), "两步都是不可用工具，应如实说明未得到结论");
    }

    @Test
    @DisplayName("全部工具不可用：一次模型都不烧，直接降级并列出不可用工具")
    void allToolsDownSkipsModel() {
        ScriptedModel model = new ScriptedModel().script("{\"action\":\"finish\",\"answer\":\"编一个\"}");
        CountingTool a = new CountingTool("temporal_evidence", false, "x");
        CountingTool b = new CountingTool("nl2sql", false, "x");

        AgentTrace trace = new ReActOrchestrator(model, List.of(a, b)).run("任意问题", NOW, null);

        assertEquals(0, model.calls(), "工具全挂时不该调用模型");
        assertTrue(trace.steps().isEmpty());
        assertTrue(trace.degradedReason().contains("全部工具不可用"));
        assertTrue(trace.degradedReason().contains("nl2sql"));
        assertFalse(trace.answered());
    }

    @Test
    @DisplayName("模型不可用：记 UNAVAILABLE 并如实给出原因，不给假答案")
    void modelDownDegrades() {
        ScriptedModel model = new ScriptedModel().down();
        CountingTool tool = new CountingTool("temporal_evidence", true, "x");

        AgentTrace trace = new ReActOrchestrator(model, List.of(tool)).run("最近7天有什么变化", NOW, null);

        assertEquals(AgentTrace.Outcome.UNAVAILABLE, trace.steps().get(0).outcome());
        assertTrue(trace.degradedReason().contains("模型不可用"));
        assertFalse(trace.answered());
        assertEquals(0, tool.count);
    }

    @Test
    @DisplayName("工具执行抛异常：按这次调用失败处理并回喂错误，不把编排带崩")
    void toolThrowsIsCaught() {
        ScriptedModel model = new ScriptedModel().script(
                "{\"thought\":\"查\",\"action\":\"boom\",\"arguments\":{}}",
                "{\"thought\":\"换好\",\"action\":\"ok_tool\",\"arguments\":{}}",
                "{\"action\":\"finish\",\"answer\":\"用第二个工具的结果\"}");
        AgentTool boom = new AgentTool() {
            public String name() { return "boom"; }
            public String description() { return "会抛异常"; }
            public Map<String, String> parameters() { return Map.of(); }
            public boolean available() { return true; }
            public ToolResult execute(Map<String, Object> a) { throw new IllegalStateException("内部炸了"); }
        };
        CountingTool ok = new CountingTool("ok_tool", true, "fine");

        AgentTrace trace = new ReActOrchestrator(model, List.of(boom, ok)).run("问题", NOW, 3);

        assertEquals(AgentTrace.Outcome.UNAVAILABLE, trace.steps().get(0).outcome());
        assertTrue(trace.steps().get(0).observation().contains("内部炸了"));
        assertEquals(1, ok.count);
        assertTrue(trace.answered());
    }

    // ---------------------------------------------------------------- 上限与可回放

    @Test
    @DisplayName("步数用尽：有成功调用则如实标注未收尾，不假装完成")
    void maxStepsExhausted() {
        ScriptedModel model = new ScriptedModel().script(
                "{\"thought\":\"一\",\"action\":\"t\",\"arguments\":{}}",
                "{\"thought\":\"二\",\"action\":\"t\",\"arguments\":{}}");
        CountingTool tool = new CountingTool("t", true, "x");

        AgentTrace trace = new ReActOrchestrator(model, List.of(tool)).run("问题", NOW, 2);

        assertEquals(2, trace.steps().size());
        assertEquals(2, tool.count);
        assertFalse(trace.answered(), "没收到 finish 就不算答出来");
        assertTrue(trace.degradedReason().contains("步数上限"));
        assertTrue(trace.degradedReason().contains("t"));
    }

    @Test
    @DisplayName("可回放视图：字段完整，steps 与轨迹一一对应，参数逐字保留")
    void replayViewIsComplete() {
        ScriptedModel model = new ScriptedModel().script(
                "{\"thought\":\"查\",\"action\":\"temporal_evidence\","
                        + "\"arguments\":{\"centerId\":\"20210001\",\"depth\":\"1\"}}",
                "{\"thought\":\"答\",\"action\":\"finish\",\"answer\":\"结论\"}");
        CountingTool tool = new CountingTool("temporal_evidence", true, "ok");

        AgentTrace trace = new ReActOrchestrator(model, List.of(tool)).run("问题", NOW, null);
        Map<String, Object> view = trace.toReplayView();

        assertEquals("问题", view.get("question"));
        assertEquals("2026-12-05T06:00:00Z", view.get("startedAt"));
        assertEquals(Boolean.TRUE, view.get("answered"));
        assertEquals(Boolean.FALSE, view.get("degraded"));
        assertEquals(List.of("temporal_evidence"), view.get("usedTools"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> steps = (List<Map<String, Object>>) view.get("steps");
        assertEquals(2, steps.size());
        assertEquals("查", steps.get(0).get("thought"));
        assertEquals("temporal_evidence", steps.get(0).get("action"));
        assertEquals("OK", steps.get(0).get("outcome"));
        @SuppressWarnings("unchecked")
        Map<String, Object> args = (Map<String, Object>) steps.get(0).get("arguments");
        assertEquals("20210001", args.get("centerId"));
        assertEquals("1", args.get("depth"), "参数原样保留，不做类型纠正");
        assertEquals("结论", view.get("finalAnswer"));
        assertEquals("ok", steps.get(0).get("observation"));
    }

    @Test
    @DisplayName("系统提示列出全部工具与输出格式，不可用的工具带标记")
    void systemPromptListsTools() {
        CountingTool up = new CountingTool("alpha", true, "x");
        CountingTool down = new CountingTool("beta", false, "x");
        ReActOrchestrator o = new ReActOrchestrator(new ScriptedModel(), List.of(up, down));
        String p = o.buildSystemPrompt();

        assertTrue(p.contains("alpha"));
        assertTrue(p.contains("beta"));
        assertTrue(p.contains("[当前不可用]"), "不可用工具要标出来，否则模型会一直挑它");
        assertTrue(p.contains("finish"));
        assertTrue(p.contains("centerId"));
        int ai = p.indexOf("alpha");
        int bi = p.indexOf("beta");
        assertTrue(ai < bi, "工具按名字排序，保证两次启动提示词一致");
    }

    // ---------------------------------------------------------------- 解析

    @Test
    @DisplayName("解析：正常 JSON、被散文包裹、多逗号、坏 JSON 四类行为")
    void parseDecisionEdgeCases() {
        ReActOrchestrator.Decision d1 = ReActOrchestrator.parseDecision(
                "{\"thought\":\"t\",\"action\":\"a\",\"arguments\":{\"k\":\"v\"}}");
        assertFalse(d1.finish());
        assertEquals("a", d1.action());
        assertEquals("v", d1.arguments().get("k"));

        ReActOrchestrator.Decision d2 = ReActOrchestrator.parseDecision(
                "好的，我来查：{\"action\":\"finish\",\"answer\":\"答\"} 完毕");
        assertTrue(d2.finish(), "散文包裹也要能取出 JSON");
        assertEquals("答", d2.answer());

        ReActOrchestrator.Decision d3 = ReActOrchestrator.parseDecision(
                "{\"action\":\"a\",,\"arguments\":{,\"k\":\"v\"}}");
        assertEquals("a", d3.action(), "多余逗号能救则救");

        ReActOrchestrator.Decision d4 = ReActOrchestrator.parseDecision("我觉得答案是 42");
        assertTrue(d4.malformed(), "没有 JSON 就是格式错误，不猜内容");
        assertNull(d4.action());
    }
}
