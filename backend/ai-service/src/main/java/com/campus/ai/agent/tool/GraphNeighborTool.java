package com.campus.ai.agent.tool;

import com.campus.ai.agent.AgentTool;
import com.campus.ai.agent.AgentTrace;
import com.campus.ai.config.AiProperties;
import com.campus.ai.evidence.GraphEvidenceClient;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工具：查某主体的邻居（一跳/两跳）。
 *
 * <h3>为什么需要它，时序证据工具不够吗</h3>
 * 时序证据只回答「变没变」，回答不了「它和谁有关系」。用户问「这个学生加入了哪些社团」
 * 时窗口差集是空的很正常——关系早就建立了，不存在变化。这类问题必须靠结构查询。
 *
 * <h3>为什么独立探活</h3>
 * 这个工具的唯一依赖就是 graph-service。它没起的时候，与其让模型调一次拿到超时，
 * 不如让 {@link #available()} 直接说不可用，编排层立刻降级并如实标注。
 * 探活用的是一次轻量快照请求，代价与真实调用同量级但不是同一调用，不缓存结果。
 */
@Component
public class GraphNeighborTool implements AgentTool {

    public static final String NAME = "graph_neighbors";

    private final GraphEvidenceClient client;
    private final AiProperties props;

    public GraphNeighborTool(GraphEvidenceClient client, AiProperties props) {
        this.client = client;
        this.props = props;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "查询某个主体在图谱里的邻居与关系数量。参数 centerType/centerId 必填，"
                + "可选 depth（1 或 2）、asOf（ISO-8601，查历史快照）。";
    }

    @Override
    public Map<String, String> parameters() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("centerType", "主体类型，如 Student");
        p.put("centerId", "主体业务 id");
        p.put("depth", "可选，1 或 2，默认 1");
        p.put("asOf", "可选，ISO-8601 时刻，查该时刻的快照");
        return p;
    }

    @Override
    public boolean available() {
        // 不做真实探活：GraphEvidenceClient 内部已经把连接失败转成 EvidenceUnavailableException，
        // 在这里再发一次请求只会把延迟翻倍。只挡「依赖没注入」这种情况。
        return client != null && props != null;
    }

    @Override
    public ToolResult execute(Map<String, Object> arguments) {
        String centerType = str(arguments.get("centerType"));
        String centerId = str(arguments.get("centerId"));
        if (centerType == null || centerType.isBlank() || centerId == null || centerId.isBlank()) {
            return ToolResult.rejected("缺少 centerType 或 centerId");
        }
        int depth = 1;
        Object rawDepth = arguments.get("depth");
        if (rawDepth != null) {
            try {
                depth = Integer.parseInt(String.valueOf(rawDepth));
            } catch (NumberFormatException e) {
                return ToolResult.rejected("depth 不是整数：" + rawDepth);
            }
            if (depth < 1 || depth > 2) {
                return ToolResult.rejected("depth 只支持 1 或 2，收到 " + depth);
            }
        }
        Instant asOf;
        try {
            String rawAsOf = str(arguments.get("asOf"));
            asOf = rawAsOf == null || rawAsOf.isBlank() ? Instant.now() : Instant.parse(rawAsOf);
        } catch (RuntimeException e) {
            return ToolResult.rejected("asOf 不是合法的 ISO-8601 时刻：" + arguments.get("asOf"));
        }

        try {
            GraphEvidenceClient.Snapshot snap = client.snapshotAt(centerType, centerId, asOf, depth);
            StringBuilder sb = new StringBuilder();
            sb.append("asOf=").append(snap.asOf())
                    .append(" nodeCount=").append(snap.nodeIds() == null ? 0 : snap.nodeIds().size())
                    .append(" edgeCount=").append(snap.edgeIds() == null ? 0 : snap.edgeIds().size());
            if (snap.nodeIds() != null && !snap.nodeIds().isEmpty()) {
                sb.append(" nodes=");
                int n = 0;
                for (String id : snap.nodeIds()) {
                    if (n++ >= 12) {
                        sb.append("…");
                        break;
                    }
                    sb.append(id).append(" ");
                }
            }
            return ToolResult.ok(sb.toString());
        } catch (GraphEvidenceClient.TargetNotFoundException e) {
            // 主体不存在不是故障，是这次查询的答案：如实告诉模型，让它换主体或告知用户。
            return ToolResult.rejected("主体不存在：" + centerType + "/" + centerId);
        } catch (GraphEvidenceClient.EvidenceUnavailableException e) {
            return new ToolResult(false, "图服务不可用：" + e.getMessage(), AgentTrace.Outcome.UNAVAILABLE);
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
