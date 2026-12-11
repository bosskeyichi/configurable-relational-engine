package com.campus.graph.dto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 图同步消息。同时用于：
 * <ul>
 *   <li>Kafka topic {@code campus.graph.sync}（ADR-07 唯一合法外部写入通道）；</li>
 *   <li>内部接口 {@code POST /api/graph/sync} 的请求体（docs/API契约.md §4.7，仅供运维补数）。</li>
 * </ul>
 * 入参示例：
 * <pre>
 * {"op":"UPSERT","nodeType":"Student","nodeId":"20210001","props":{"name":"张三"},
 *  "edges":[{"type":"TAKES","to":"C:1001","props":{"score":88.5}}]}
 * </pre>
 */
public class GraphSyncMessage {

    /** UPSERT | DELETE */
    private String op;
    private String nodeType;
    private String nodeId;
    private Map<String, Object> props = new LinkedHashMap<>();
    /** 以当前节点为起点的边 */
    private List<EdgeSpec> edges = new ArrayList<>();
    /** 事件来源，落 graph_sync_log.source：KAFKA/HTTP/BATCH */
    private String source;
    /** 幂等键，Kafka 重投时去重 */
    private String eventId;

    public String getOp() {
        return op;
    }

    public void setOp(String op) {
        this.op = op;
    }

    public String getNodeType() {
        return nodeType;
    }

    public void setNodeType(String nodeType) {
        this.nodeType = nodeType;
    }

    public String getNodeId() {
        return nodeId;
    }

    public void setNodeId(String nodeId) {
        this.nodeId = nodeId;
    }

    public Map<String, Object> getProps() {
        return props;
    }

    public void setProps(Map<String, Object> props) {
        this.props = props == null ? new LinkedHashMap<>() : props;
    }

    public List<EdgeSpec> getEdges() {
        return edges;
    }

    public void setEdges(List<EdgeSpec> edges) {
        this.edges = edges == null ? new ArrayList<>() : edges;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getEventId() {
        return eventId;
    }

    public void setEventId(String eventId) {
        this.eventId = eventId;
    }

    /**
     * 一条边：{type:"TAKES", to:"C:1001", props:{...}}。
     * to 支持全局 id（C:1001）或裸业务 id（1001），由服务端按关系类型推断目标类型。
     */
    public static class EdgeSpec {
        private String type;
        private String to;
        private Map<String, Object> props = new LinkedHashMap<>();

        public String getType() {
            return type;
        }

        public void setType(String type) {
            this.type = type;
        }

        public String getTo() {
            return to;
        }

        public void setTo(String to) {
            this.to = to;
        }

        public Map<String, Object> getProps() {
            return props;
        }

        public void setProps(Map<String, Object> props) {
            this.props = props == null ? new LinkedHashMap<>() : props;
        }
    }
}
