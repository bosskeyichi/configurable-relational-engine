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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 图节点目录客户端：从 graph-service 取"图里有哪些节点"，供语义向量回填使用。
 *
 * <h3>为什么回填要问图服务要节点清单</h3>
 * 回填的目标是"图上每个节点都有一条向量"。节点清单只有图服务知道：lite 档在内存里，
 * full 档在 Neo4j 里，ai-side 两个都不该直连——直连就把档位绑死了。走 HTTP 拿目录，
 * 两种存储对 ai 侧是同一个接口。

 * <h3>为什么分页拉而不是一次拉全</h3>
 * 图规模会涨。一次拉全在 1185 个节点时没问题，在两万个节点时就是把整图塞进一个响应体，
 * 而调用方（回填）本来就是分批处理的，一次拿一点更省内存也更容易在中途失败后重来。
 *
 * <h3>为什么失败要抛而不是返回空目录</h3>
 * 返回空目录与"图里真的没有节点"在调用方看来完全一样，前者会让一次回填"成功跑了 0 条"
 * 并被当成正常结果。这与 {@link GraphEvidenceClient} 同一条纪律：空与故障必须分开。
 */
public class GraphNodeCatalogClient {

    private static final Logger log = LoggerFactory.getLogger(GraphNodeCatalogClient.class);

    /** 与 graph-service 的分页上限一致；超过会被服务端收敛，这里不重复判断。 */
    public static final int PAGE_SIZE = 500;

    /** 单页请求上限。目录可能很大，但每页 500 条已经很快，给 5 秒足够。 */
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

    /** 拉取的页数硬上限，防止服务端 totalPages 异常时无限翻页。 */
    static final int MAX_PAGES = 200;

    /** 节点目录需要管理端身份：与 GraphAdminController 的角色通道同源。 */
    static final String ROLES = "ADMIN";

    private final AiProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final Duration timeout;

    public GraphNodeCatalogClient(AiProperties props, ObjectMapper mapper) {
        this(props, mapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
                DEFAULT_TIMEOUT);
    }

    /** 供测试注入短超时与桩服务。 */
    public GraphNodeCatalogClient(AiProperties props, ObjectMapper mapper, HttpClient http,
                                  Duration timeout) {
        this.props = props;
        this.mapper = mapper;
        this.http = http;
        this.timeout = timeout;
    }

    /** 目录里的一个节点。{@code nodeId} 是业务主键的数值形式，回填入表用。 */
    public record CatalogNode(String globalId, String nodeType, long nodeId, Map<String, Object> props) {
    }

    /** 一页节点。 */
    public record NodePage(int page, int size, long total, int totalPages,
                           boolean snapshotTruncated, List<CatalogNode> items) {
    }

    /** 取一页。 */
    public NodePage page(String nodeType, int page, int size) {
        StringBuilder url = new StringBuilder(base()).append("/api/graph/admin/node-catalog")
                .append("?page=").append(Math.max(1, page))
                .append("&size=").append(size <= 0 ? PAGE_SIZE : size);
        if (nodeType != null && !nodeType.isBlank()) {
            url.append("&nodeType=").append(enc(nodeType));
        }
        JsonNode data = get(url.toString());
        List<CatalogNode> items = new ArrayList<>();
        int skipped = 0;
        for (JsonNode n : data.path("items")) {
            String gid = n.path("globalId").asText("");
            String type = n.path("nodeType").asText("");
            String raw = businessIdOf(gid);
            if (gid.isBlank() || type.isBlank() || raw == null) {
                skipped++;
                continue;
            }
            Long id = asLong(raw);
            if (id == null) {
                // 业务主键不是数字的节点无法写进 graph_node_embedding（node_id 是 bigint）。
                // 这属于数据形状问题，跳过并计数，不编一个 id 补上。
                skipped++;
                continue;
            }
            Map<String, Object> attrs = new LinkedHashMap<>();
            JsonNode pr = n.path("props");
            if (pr.isObject()) {
                pr.fields().forEachRemaining(e -> attrs.put(e.getKey(), toJava(e.getValue())));
            }
            items.add(new CatalogNode(gid, type, id, attrs));
        }
        if (skipped > 0) {
            log.warn("节点目录第 {} 页有 {} 条因 id 非数值或缺字段被跳过", page, skipped);
        }
        return new NodePage(data.path("page").asInt(page), data.path("size").asInt(size),
                data.path("total").asLong(0), data.path("totalPages").asInt(0),
                data.path("snapshotTruncated").asBoolean(false), items);
    }

    /**
     * 翻完全部页。
     *
     * <p>翻页依据是 {@code totalPages}，不是"某页为空就停"：空页可能来自并发删除，
     * 也可能来自服务端的分页实现问题，两种情况都不该让调用方以为"拉全了"。
     */
    public List<CatalogNode> allNodes() {
        List<CatalogNode> out = new ArrayList<>();
        NodePage first = page(null, 1, PAGE_SIZE);
        out.addAll(first.items());
        int totalPages = Math.min(first.totalPages(), MAX_PAGES);
        if (first.totalPages() > MAX_PAGES) {
            log.warn("节点目录共 {} 页，超过上限 {}，只取前 {} 页", first.totalPages(), MAX_PAGES, MAX_PAGES);
        }
        for (int p = 2; p <= totalPages; p++) {
            out.addAll(page(null, p, PAGE_SIZE).items());
        }
        return out;
    }

    /** 图规模与按类型分布，回填前后核对用。 */
    public Map<String, Object> stats() {
        JsonNode data = get(base() + "/api/graph/admin/node-catalog/stats");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nodeCount", data.path("nodeCount").asInt(0));
        out.put("edgeCount", data.path("edgeCount").asInt(0));
        out.put("maxNodes", data.path("maxNodes").asInt(0));
        out.put("snapshotTruncated", data.path("snapshotTruncated").asBoolean(false));
        Map<String, Object> byType = new LinkedHashMap<>();
        data.path("byType").fields().forEachRemaining(e -> byType.put(e.getKey(), e.getValue().asInt()));
        out.put("byType", byType);
        return out;
    }

    private JsonNode get(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(timeout)
                    .header("X-User-Roles", ROLES)
                    .GET()
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                throw new GraphEvidenceClient.EvidenceUnavailableException(
                        "节点目录 HTTP " + resp.statusCode());
            }
            JsonNode root = mapper.readTree(resp.body());
            int code = root.path("code").asInt(-1);
            if (code != 0) {
                // 30003 内部令牌无效是本接口最可能的失败：不伪装成"图里没节点"。
                throw new GraphEvidenceClient.EvidenceUnavailableException(
                        "节点目录业务码 " + code + "：" + root.path("message").asText(""));
            }
            return root.path("data");
        } catch (GraphEvidenceClient.EvidenceUnavailableException e) {
            throw e;
        } catch (Exception e) {
            // 同 GraphEvidenceClient：getMessage() 可能为 null，带上异常类型才能定位。
            throw new GraphEvidenceClient.EvidenceUnavailableException(
                    "取节点目录失败: " + OllamaEmbeddingClient.describe(e));
        }
    }

    /**
     * 从图内全局 id 取业务主键。
     *
     * <p>形状（graph-service {@code GraphIds}）：default 租户 {@code S:1}，
     * 其他租户 {@code t2|S:1}。顺序不能反：先剥类型前缀会撞上竖线得到残片。
     */
    static String businessIdOf(String globalId) {
        if (globalId == null || globalId.isBlank()) {
            return null;
        }
        String rest = globalId;
        int bar = rest.indexOf('|');
        if (bar > 0) {
            rest = rest.substring(bar + 1);
        }
        int colon = rest.indexOf(':');
        String id = colon < 0 ? rest : rest.substring(colon + 1);
        return id.isBlank() ? null : id;
    }

    private static Long asLong(String raw) {
        try {
            return Long.parseLong(raw.trim());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Object toJava(JsonNode v) {
        if (v == null || v.isNull()) {
            return null;
        }
        if (v.isBoolean()) {
            return v.asBoolean();
        }
        if (v.isIntegralNumber()) {
            return v.asLong();
        }
        if (v.isFloatingPointNumber()) {
            return v.asDouble();
        }
        if (v.isTextual()) {
            return v.asText();
        }
        // 嵌套结构直接转字符串：回填只用它拼语义文本，不需要保留类型。
        return v.toString();
    }

    private static String enc(String v) {
        return URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8);
    }

    private String base() {
        String b = props.getGraphBaseUrl();
        return (b == null || b.isBlank() ? "http://127.0.0.1:8084" : b).replaceAll("/+$", "");
    }
}
