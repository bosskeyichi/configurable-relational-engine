package com.campus.ai.evidence;

import com.campus.ai.config.AiProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 图证据只读客户端（§104 E2-4，docs/第八轮 §2.1 的 snapshotAt / changesBetween）。
 *
 * <h3>为什么直接调 graph-service 而不是查库</h3>
 * asOf 的时间窗判定与租户前缀都在 graph-service 里，且第三轮已经冻结了口径。
 * 从 ai 侧另写一份查询，等于给同一个"某时刻的图"造第二个实现；
 * 两边只要有一处边界差一天，同一句问话的两个答案就都"看起来对"。
 *
 * <h3>为什么超时必须短、失败必须抛</h3>
 * 这是问答链路的第一跳。超时给长了，用户等十秒拿到一句"图服务很忙"；
 * 给短了才可能退回结构化路径。失败不吞：EvidenceTimeline 拿到空差集会产出一份
 * "什么都没变"的证据包，那是把故障说成事实。
 *
 * <h3>为什么差异在这里算而不是让图服务算</h3>
 * 图服务没有"两时刻差集"接口（第四轮只提供单时刻快照）。在客户端算差集，
 * 语义清楚：两次快照的节点/边 id 集合之差。缺点是两次请求之间若发生写入，
 * 差集里会混进窗口外的变化——这由调用方把 asOf 固定为同一时刻来避免。
 */
public class GraphEvidenceClient {

    private static final Logger log = LoggerFactory.getLogger(GraphEvidenceClient.class);

    public static final String PATH_GRAPH = "/api/graph/graph";
    public static final String PATH_AUDIT_EVENTS = "/api/graph/audit/events";

    /** 单次请求上限。问答链路首跳，宁可早失败退回结构化。 */
    static final Duration DEFAULT_TIMEOUT = Duration.ofMillis(2500);

    /** 目标不存在业务码（graph-service ErrorCode 40002）。 */
    static final int CODE_TARGET_NOT_FOUND = 40002;

    /** 单页拉满。审计接口默认分页更小，这里显式要满，避免"少了一半事件"却没人发现。 */
    static final int EVENT_PAGE_SIZE = 200;
    /** 事件条数硬上限，防止一个宽窗口把内存吃满。 */
    static final int MAX_EVENTS = 1000;

    private final AiProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final Duration timeout;
    private final String roles;

    public GraphEvidenceClient(AiProperties props, ObjectMapper mapper) {
        this(props, mapper, HttpClient.newBuilder().connectTimeout(Duration.ofMillis(800)).build(),
                DEFAULT_TIMEOUT, "ADMIN");
    }

    /** 供测试注入短超时与桩服务。 */
    public GraphEvidenceClient(AiProperties props, ObjectMapper mapper, HttpClient http,
                               Duration timeout, String roles) {
        this.props = props;
        this.mapper = mapper;
        this.http = http;
        this.timeout = timeout;
        this.roles = roles;
    }

    /** 一张快照里的节点与边，只保留 id 与类型——差集只需要这两样。 */
    public record Snapshot(String centerType, String centerId, Instant asOf,
                           Map<String, String> nodeTypeOf, Map<String, String> edgeTypeOf) {

        public Snapshot {
            nodeTypeOf = nodeTypeOf == null ? Map.of() : Map.copyOf(nodeTypeOf);
            edgeTypeOf = edgeTypeOf == null ? Map.of() : Map.copyOf(edgeTypeOf);
        }

        /** 边 id → 边类型，供差集归组。 */
        public Set<String> nodeIds() {
            return new LinkedHashSet<>(nodeTypeOf.keySet());
        }

        public Set<String> edgeIds() {
            return new LinkedHashSet<>(edgeTypeOf.keySet());
        }
    }

    /**
     * 取某时刻的子图快照。
     *
     * @param asOf ISO-8601 带偏移的时间；null 表示"现在"
     */
    public Snapshot snapshotAt(String centerType, String centerId, Instant asOf, int depth) {
        StringBuilder url = new StringBuilder(base()).append(PATH_GRAPH)
                .append("?centerType=").append(enc(centerType))
                .append("&centerId=").append(enc(centerId))
                .append("&depth=").append(depth);
        if (asOf != null) {
            url.append("&asOf=").append(enc(asOf.toString()));
        }
        JsonNode data = get(url.toString(), Map.of());
        Map<String, String> nodes = new LinkedHashMap<>();
        for (JsonNode n : data.path("nodes")) {
            String id = n.path("id").asText("");
            if (!id.isBlank()) {
                nodes.put(id, n.path("label").asText(""));
            }
        }
        Map<String, String> edges = new LinkedHashMap<>();
        for (JsonNode e : data.path("edges")) {
            String id = e.path("id").asText("");
            if (!id.isBlank()) {
                edges.put(id, e.path("type").asText(""));
            }
        }
        return new Snapshot(centerType, centerId, asOf, nodes, edges);
    }

    /** 取窗口内的事件（只读）。{@code from}/{@code to} 为闭区间。 */
    public List<EvidenceTimeline.EventFact> eventsBetween(Instant from, Instant to, String sceneId,
                                                          List<String> subjectTypes) {
        if (from == null || to == null) {
            throw new IllegalArgumentException("事件窗口两端都必须给：缺一端等于问了一个没有边界的区间");
        }
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("事件窗口终点早于起点");
        }
        StringBuilder url = new StringBuilder(base()).append(PATH_AUDIT_EVENTS)
                .append("?from=").append(enc(from.toString()))
                .append("&to=").append(enc(to.toString()))
                .append("&page=1&size=").append(EVENT_PAGE_SIZE);
        if (sceneId != null && !sceneId.isBlank()) {
            url.append("&sceneId=").append(enc(sceneId));
        }
        JsonNode data = get(url.toString(), Map.of("X-User-Roles", roles));
        List<EvidenceTimeline.EventFact> out = new ArrayList<>();
        // 分页字段以 graph-service 的 PageResult 为准：items/page/size/total/sizeClamped。
        // 之前猜成 records/list 会静默取空——事件永远 0 条，而"窗口内没有事件"与"字段读错了"
        // 在结果上完全一样，这种错最难查。真实链路实测确认字段是 items。
        JsonNode rows = data.path("items");
        for (JsonNode row : rows) {
            if (out.size() >= MAX_EVENTS) {
                log.warn("事件窗口超过 {} 条，已截断；调用方应收窄窗口", MAX_EVENTS);
                break;
            }
            String key = row.path("eventKey").asText("");
            String type = row.path("eventType").asText("");
            if (key.isBlank() || type.isBlank()) {
                // 缺幂等键或类型的事件无法回溯，直接跳过而不是编一个 refId 补上。
                continue;
            }
            Instant at = parseInstant(row.path("occurredAt").asText(null));
            Map<String, Object> detail = new LinkedHashMap<>();
            if (row.hasNonNull("detail")) {
                detail.put("detail", row.path("detail").asText());
            }
            if (row.hasNonNull("status")) {
                detail.put("status", row.path("status").asText());
            }
            if (row.hasNonNull("traceId")) {
                detail.put("traceId", row.path("traceId").asText());
            }
            out.add(new EvidenceTimeline.EventFact(key, type, at,
                    subjectTypes == null || subjectTypes.isEmpty() ? "Graph" : subjectTypes.get(0),
                    row.path("sceneId").asText(""), detail));
        }
        return out;
    }

    /**
     * 两个快照的差集。
     *
     * <p>节点差集按类型归组，边差集按边类型归组：一条边消失只说明"少了一条"，
     * 说明不了消失的是什么关系，归组之后才说得清是 TAKES 少了还是 JOINS 少了。
     */
    public List<EvidenceTimeline.Delta> diff(Snapshot before, Snapshot after) {
        if (before == null || after == null) {
            throw new IllegalArgumentException("差集需要两张快照");
        }
        List<EvidenceTimeline.Delta> out = new ArrayList<>();

        Map<String, List<String>> addedNodes = new LinkedHashMap<>();
        Map<String, List<String>> removedNodes = new LinkedHashMap<>();
        for (String id : after.nodeIds()) {
            if (!before.nodeIds().contains(id)) {
                addedNodes.computeIfAbsent(after.nodeTypeOf().getOrDefault(id, "Unknown"), k -> new ArrayList<>()).add(id);
            }
        }
        for (String id : before.nodeIds()) {
            if (!after.nodeIds().contains(id)) {
                removedNodes.computeIfAbsent(before.nodeTypeOf().getOrDefault(id, "Unknown"), k -> new ArrayList<>()).add(id);
            }
        }
        Set<String> nodeTypes = new LinkedHashSet<>();
        nodeTypes.addAll(addedNodes.keySet());
        nodeTypes.addAll(removedNodes.keySet());
        for (String type : nodeTypes) {
            out.add(new EvidenceTimeline.Delta(type, after.centerId(),
                    null, addedNodes.getOrDefault(type, List.of()), removedNodes.getOrDefault(type, List.of())));
        }

        Map<String, List<String>> addedEdges = new LinkedHashMap<>();
        Map<String, List<String>> removedEdges = new LinkedHashMap<>();
        for (String id : after.edgeIds()) {
            if (!before.edgeIds().contains(id)) {
                addedEdges.computeIfAbsent(after.edgeTypeOf().getOrDefault(id, "Unknown"), k -> new ArrayList<>()).add(id);
            }
        }
        for (String id : before.edgeIds()) {
            if (!after.edgeIds().contains(id)) {
                removedEdges.computeIfAbsent(before.edgeTypeOf().getOrDefault(id, "Unknown"), k -> new ArrayList<>()).add(id);
            }
        }
        Set<String> edgeTypes = new LinkedHashSet<>();
        edgeTypes.addAll(addedEdges.keySet());
        edgeTypes.addAll(removedEdges.keySet());
        for (String type : edgeTypes) {
            out.add(new EvidenceTimeline.Delta(after.centerType(), after.centerId(),
                    type, addedEdges.getOrDefault(type, List.of()), removedEdges.getOrDefault(type, List.of())));
        }
        return out;
    }

    private JsonNode get(String url, Map<String, String> headers) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(timeout)
                    .header("Accept", "application/json")
                    .GET();
            headers.forEach(b::header);
            HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                throw new EvidenceUnavailableException("图服务返回 HTTP " + resp.statusCode() + "：" + url);
            }
            JsonNode root = mapper.readTree(resp.body());
            int code = root.path("code").asInt(-1);
            if (code == CODE_TARGET_NOT_FOUND) {
                // 目标不存在与"服务不可用"必须分开：前者是业务答案（查无此节点），后者是故障。
                // 混成一个异常，用户会看到"图服务不可用"却去重启服务。
                throw new TargetNotFoundException(root.path("message").asText("目标不存在"));
            }
            if (code != 0) {
                throw new EvidenceUnavailableException("图服务业务码 " + code + "：" + root.path("message").asText(""));
            }
            return root.path("data");
        } catch (EvidenceUnavailableException e) {
            throw e;
        } catch (Exception e) {
            // 拼接异常类型名：ConnectException 的 getMessage() 在部分平台是 null，
            // 只写 getMessage() 会得到"取图证据失败: null"，现场看不出是端口还是网络。
            throw new EvidenceUnavailableException("取图证据失败: " + OllamaEmbeddingClient.describe(e));
        }
    }

    private static Instant parseInstant(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(text);
        } catch (Exception ignored) {
            try {
                return java.time.OffsetDateTime.parse(text).toInstant();
            } catch (Exception e) {
                return null;
            }
        }
    }

    private static String enc(String v) {
        return URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8);
    }

    private String base() {
        String b = props.getGraphBaseUrl();
        return (b == null || b.isBlank() ? "http://127.0.0.1:8084" : b).replaceAll("/+$", "");
    }

    /** 图证据不可用（服务未起 / 非 200 / 业务码非 0）。 */
    public static class EvidenceUnavailableException extends RuntimeException {
        public EvidenceUnavailableException(String message) {
            super(message);
        }
    }

    /** 目标节点不存在（40002）。这是业务结果，不是故障。 */
    public static class TargetNotFoundException extends EvidenceUnavailableException {
        public TargetNotFoundException(String message) {
            super(message);
        }
    }
}
