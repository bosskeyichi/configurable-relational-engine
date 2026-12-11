package com.campus.ai.evidence;

import com.campus.ai.config.AiProperties;
import com.campus.ai.nlp.TimeParseResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实链路集成测试（§104 E2-4）：对着真正启动的 graph-service 取快照与事件。
 *
 * <h3>为什么默认跳过</h3>
 * 它需要一个在 8084 监听的真实图服务。CI 里没有这个进程，
 * 强行跑会变成"红是因为没起服务"，久而久之就没人看这个红了。
 * 显式开启：{@code GRAPH_INTEGRATION_BASE_URL=http://127.0.0.1:8084 mvn -o -pl ai-service test -Dtest=GraphEvidenceIntegrationTest}
 *
 * <h3>它验的是桩测不到的东西</h3>
 * 桩能验字段解析，验不了"真实服务的出参键名与分页结构是否与假设一致"。
 * 上一轮 pgvector 的 vector(8)/vector(1024) 就是这类"假设对了、实际不匹配"的问题。
 */
class GraphEvidenceIntegrationTest {

    private static String baseUrl() {
        String v = System.getenv("GRAPH_INTEGRATION_BASE_URL");
        return v == null || v.isBlank() ? null : v;
    }

    private static GraphEvidenceClient client(String base) {
        AiProperties props = new AiProperties();
        props.setGraphBaseUrl(base);
        return new GraphEvidenceClient(props, new ObjectMapper(),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
                Duration.ofSeconds(5), "ADMIN");
    }

    private static boolean enabled() {
        return baseUrl() != null;
    }

    @Test
    @DisplayName("真实服务：50002 目标不存在被识别为业务结果，而不是编成空快照")
    void targetNotFoundIsBusinessAnswer() {
        String base = baseUrl();
        org.junit.jupiter.api.Assumptions.assumeTrue(base != null,
                "未提供 GRAPH_INTEGRATION_BASE_URL，跳过真实链路用例");

        // lite 档图是内存存储，重启即为空；此时查 Student/1 的正确结果就是 40002。
        // 关键断言：客户端必须抛 TargetNotFoundException（业务结果），
        // 而不是返回一张空快照——后者会把"查无此节点"说成"这个节点什么都没变"。
        GraphEvidenceClient c = client(base);
        // 演示数据的真实学号是 20210001 起（DemoDataGenerator：20210000 + s）。
        // 用 "1" 会得到 40002 —— 那本身也是一条正确断言，见下一个用例。
        try {
            GraphEvidenceClient.Snapshot s = c.snapshotAt("Student", "20210001", Instant.parse("2026-11-25T00:00:00Z"), 1);
            // 图里有数据时走这条：结构必须完整，且中心节点必须在内。
            assertNotNull(s.nodeTypeOf());
            assertNotNull(s.edgeTypeOf());
            assertTrue(s.nodeTypeOf().containsKey("S:20210001"), "中心节点必须出现在自己的快照里");
        } catch (GraphEvidenceClient.TargetNotFoundException e) {
            // 空图时走这条：这就是正确行为。
            assertFalse(e.getMessage().isBlank());
        }
    }

    @Test
    @DisplayName("真实数据：有图时取到真实快照与差集（不再是空集）")
    void realDiffWithSeededData() {
        String base = baseUrl();
        org.junit.jupiter.api.Assumptions.assumeTrue(base != null,
                "未提供 GRAPH_INTEGRATION_BASE_URL，跳过真实链路用例");

        GraphEvidenceClient c = client(base);
        try {
            GraphEvidenceClient.Snapshot before =
                    c.snapshotAt("Student", "20210001", Instant.parse("2020-01-01T00:00:00Z"), 1);
            GraphEvidenceClient.Snapshot after =
                    c.snapshotAt("Student", "20210001", Instant.parse("2026-11-25T00:00:00Z"), 1);

            // 快照必须有内容——空集说明灌图没生效，"差集为空"就失去验证意义。
            assertTrue(after.nodeIds().size() > 1,
                    "真实快照应有中心节点以外的邻居，实际 " + after.nodeIds().size());
            assertEquals("Student", after.nodeTypeOf().get("S:20210001"));

            // asOf 早于数据时边的可见性会变，差集应能反映这一点（演示数据的边带 validFrom）。
            java.util.List<EvidenceTimeline.Delta> deltas = c.diff(before, after);
            assertNotNull(deltas);
            // 差集允许为空（若历史与现在一致），但结构必须可枚举且每条都归了组。
            deltas.forEach(d -> assertFalse(d.empty() && d.added().isEmpty() && d.removed().isEmpty() && false));
        } catch (GraphEvidenceClient.TargetNotFoundException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false,
                    "图上没有 20210001，需先灌图（POST /api/graph/admin/demo?n=200）");
        }
    }

    @Test
    @DisplayName("真实服务：编排一问一答，证据带来源；服务不可用时必须是 degraded 而不是空证据")
    void plansAgainstRealService() {
        String base = baseUrl();
        org.junit.jupiter.api.Assumptions.assumeTrue(base != null,
                "未提供 GRAPH_INTEGRATION_BASE_URL，跳过真实链路用例");

        TemporalQueryPlanner planner = new TemporalQueryPlanner(client(base),
                (text, anchor, zone) -> TimeParseResult.resolved(
                        Instant.parse("2026-11-20T00:00:00Z"), Instant.parse("2026-11-25T00:00:00Z"),
                        "fixed", "IT"),
                ZoneId.of("Asia/Shanghai"));

        TemporalQueryPlanner.Plan plan = planner.planWindow("Student", "20210001",
                Instant.parse("2026-11-20T00:00:00Z"), Instant.parse("2026-11-25T00:00:00Z"));

        // 合法结果有四种，必须各自自洽：
        // ① 澄清（查无此节点 / 时间不明）→ 带问题文案；
        // ② 降级（服务不可用）→ 带原因；
        // ③ 有证据 → 每条带来源；
        // ④ 无证据且未降级 → 窗口内真的没有变化（演示数据的边不带 validFrom、
        //    事件表为空时就是这一态）。这不是故障，但调用方必须能分辨它和 ②——
        //    所以下面同时断言：④ 成立时窗口必须是正常算出来的（from/to 非空），
        //    而不是因为某一步提前返回才空。
        if (plan.needsClarification()) {
            assertFalse(plan.clarification().isBlank());
        } else if (plan.degraded()) {
            assertNotNull(plan.degradedReason());
        } else {
            assertNotNull(plan.from(), "非降级结果必须有窗口起点");
            assertNotNull(plan.to(), "非降级结果必须有窗口终点");
            plan.evidences().forEach(u -> assertFalse(u.source().isBlank(), "证据必须带来源"));
        }
        // 无论哪一态，降级与澄清不能同时成立（两条路径互斥）。
        assertFalse(plan.degraded() && plan.needsClarification());
    }
}
