package com.campus.ai.evidence;

import com.campus.ai.config.AiProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 本地 Ollama embedding 客户端（ADR-03：<b>只连本地，禁止外部 API</b>）。
 *
 * <h3>为什么单独一个类而不是往 OllamaClient 里塞</h3>
 * 对话与嵌入是两种资源：对话吃显存、按 token 计时长；嵌入几乎不吃显存、可以批量并发。
 * 混在一个类里，两条路径会共享同一份超时与并发闸门，结果是一批节点向量化把对话请求拖到超时。
 * 分开之后各自的超时与并发可以独立调，也便于在 lite 档单独关掉嵌入而不影响对话。
 *
 * <h3>为什么批量接口优先、单条兜底</h3>
 * 建图时是按批灌向量（几百个节点一次），逐条调用会把建索引的耗时放大到分钟级。
 * 但 Ollama 的 {@code /api/embed} 在个别版本上不存在，只有老接口 {@code /api/embeddings}（单条）。
 * 所以先试批量、批量不可用再退回逐条——两条都走不通才报错，不静默返回空向量
 * （空向量入库等于把"没算出语义"当成"语义是零"，后续召回会永远漏掉这条）。
 */
public class OllamaEmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(OllamaEmbeddingClient.class);

    /** 本机实测存在的嵌入模型。改这里之前先 {@code ollama list} 确认 tag 真实存在。 */
    public static final String DEFAULT_MODEL = "qwen3-embedding:0.6b";
    /** 本机实测维度（qwen3-embedding:0.6b → 1024）。与 deploy/db 的 vector(8) 不一致，见类注释下方说明。 */
    public static final int DEFAULT_DIMENSION = 1024;

    private final AiProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final Duration timeout;
    private final String model;

    public OllamaEmbeddingClient(AiProperties props, ObjectMapper mapper) {
        this(props, mapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
                Duration.ofSeconds(20), DEFAULT_MODEL);
    }

    /** 供测试注入短超时与自定义传输。 */
    public OllamaEmbeddingClient(AiProperties props, ObjectMapper mapper, HttpClient http,
                                 Duration timeout, String model) {
        this.props = props;
        this.mapper = mapper;
        this.http = http;
        this.timeout = timeout;
        this.model = model;
    }

    public String model() {
        return model;
    }

    /** 单条嵌入。失败抛 {@link EmbeddingUnavailableException}，不返回空向量。 */
    public double[] embed(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("嵌入文本不能为空：空文本没有语义，算出来的向量也不代表任何东西");
        }
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("model", model);
            body.put("prompt", text);
            JsonNode root = post("/api/embeddings", body);
            double[] vec = readVector(root.path("embedding"));
            if (vec.length == 0) {
                throw new EmbeddingUnavailableException("Ollama 返回空向量: " + model);
            }
            return vec;
        } catch (EmbeddingUnavailableException e) {
            throw e;
        } catch (Exception e) {
            throw new EmbeddingUnavailableException("嵌入调用失败: " + describe(e));
        }
    }

    /**
     * 把异常压成一句可读原因。
     *
     * <h3>为什么不能只写 {@code e.getMessage()}</h3>
     * 连接被拒时 JDK 抛的是 {@code java.net.ConnectException}，它的 {@code getMessage()}
     * 在部分平台上是 {@code null}。真实实测：Ollama 端口不可达时，
     * 回填结果的 {@code unavailableReason} 是 {@code "嵌入调用失败: null"}——
     * 现场看到这句话等于没有原因，运维无法判断是端口、模型还是网络。
     * 所以拿不到 message 就退回异常类型名。
     */
    static String describe(Throwable e) {
        if (e == null) {
            return "未知错误";
        }
        String msg = e.getMessage();
        if (msg != null && !msg.isBlank()) {
            return e.getClass().getSimpleName() + ": " + msg;
        }
        return e.getClass().getName();
    }

    /**
     * 批量嵌入，保持入参顺序。
     *
     * <p>返回数组长度与输入一致；任何一条失败整体失败——部分成功更难查：
     * 调用方拿到一个长度对但中间某条为零向量的结果，建索引时不会报错，只在召回时默默漏数据。
     *
     * <h3>为什么优先 /api/embed 而不是逐条 /api/embeddings</h3>
     * 本机实测（qwen3-embedding:0.6b，热态）：单条 64~85ms，批量 16 条 300ms、32 条 490ms，
     * 折合每条 15~19ms。一千多个节点逐条要一分半以上，批量能压到二十秒内。
     * 逐条循环写在这里会让"批量"名不符实——这类差异只有在回填真实规模时才看得出来，
     * 所以本方法必须真的发批量请求。
     *
     * <h3>回落条件</h3>
     * 老版本 Ollama 只有 /api/embeddings（单条，字段 prompt/embedding）。批量返回非 200
     * 或条数对不上时退回逐条：后者慢但正确，比"报错说批量不可用"更可用。
     * 单条也失败才抛，不返回空向量。
     */
    public List<double[]> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        for (String t : texts) {
            if (t == null || t.isBlank()) {
                throw new IllegalArgumentException("嵌入文本不能为空：空文本没有语义，算出来的向量也不代表任何东西");
            }
        }
        List<double[]> batch = tryBatch(texts);
        if (batch != null) {
            return batch;
        }
        List<double[]> out = new ArrayList<>(texts.size());
        for (String t : texts) {
            out.add(embed(t));
        }
        return out;
    }

    /**
     * 走批量接口；不可用时返回 null 表示"请回落逐条"。
     *
     * <p>返回 null 而不是抛：批量接口缺失是环境差异，不是故障。
     * 但一旦批量接口返回了长度不符的结果，同样回落——部分解析出来比全错更难查。
     */
    private List<double[]> tryBatch(List<String> texts) {
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("model", model);
            var inputs = body.putArray("input");
            for (String t : texts) {
                inputs.add(t);
            }
            JsonNode root = post("/api/embed", body);
            JsonNode embeddings = root.path("embeddings");
            if (!embeddings.isArray() || embeddings.size() != texts.size()) {
                log.debug("批量嵌入返回条数与入参不一致（{} vs {}），回落逐条",
                        embeddings.isArray() ? embeddings.size() : -1, texts.size());
                return null;
            }
            List<double[]> out = new ArrayList<>(texts.size());
            for (JsonNode row : embeddings) {
                double[] vec = readVector(row);
                if (vec.length == 0) {
                    log.debug("批量嵌入存在空向量，回落逐条");
                    return null;
                }
                out.add(vec);
            }
            return out;
        } catch (Exception e) {
            // 404/500 都按"批量接口不可用"处理：老版本 Ollama 没有 /api/embed。
            log.debug("批量嵌入不可用，回落逐条: {}", e.getMessage());
            return null;
        }
    }

    /** 健康检查：模型列表里有没有这个模型。不在就返回 false，不抛。 */
    public boolean available() {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(base() + "/api/tags"))
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return false;
            }
            JsonNode models = mapper.readTree(resp.body()).path("models");
            for (JsonNode m : models) {
                if (model.equals(m.path("name").asText())) {
                    return true;
                }
            }
            log.warn("Ollama 未注册嵌入模型 {}，当前可用: {}", model, models.toString());
            return false;
        } catch (Exception e) {
            log.debug("Ollama 嵌入健康检查失败: {}", e.getMessage());
            return false;
        }
    }

    private JsonNode post(String path, ObjectNode body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(base() + path))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new EmbeddingUnavailableException("Ollama " + path + " 返回 HTTP " + resp.statusCode());
        }
        return mapper.readTree(resp.body());
    }

    private static double[] readVector(JsonNode node) {
        if (node == null || !node.isArray()) {
            return new double[0];
        }
        double[] out = new double[node.size()];
        for (int i = 0; i < node.size(); i++) {
            out[i] = node.get(i).asDouble();
        }
        return out;
    }

    private String base() {
        String b = props.getBaseUrl();
        return b == null || b.isBlank() ? "http://127.0.0.1:11434" : b.replaceAll("/+$", "");
    }

    /** 嵌入不可用（模型未注册 / Ollama 未起 / 返回非 200）。 */
    public static class EmbeddingUnavailableException extends RuntimeException {
        public EmbeddingUnavailableException(String message) {
            super(message);
        }
    }
}
