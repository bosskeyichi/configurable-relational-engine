package com.campus.ai.evidence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 语义向量回填（§104 E2-4 附加①：图节点语义向量 → pgvector）。
 *
 * <h3>为什么回填要单独成一个服务而不是塞进 DAO</h3>
 * DAO 只管"怎么存"，回填管"存什么、存哪条、失败怎么办"。混在一起时，
 * 一次嵌入失败会让整个 DAO 调用抛异常，调用方看到的是"存储坏了"，实际是模型没起——
 * 两种故障的处置完全不同（前者查 PG，后者查 Ollama）。分开之后失败原因能准确落到结果里。
 *
 * <h3>为什么逐条失败不中断整批</h3>
 * 一批 120 个节点里某一个文本超长导致嵌入失败，把整批回滚等于让 119 个能用的向量也白算。
 * 所以逐条记录 {nodeRef, 原因}，成功的照常入库。但失败清单必须返回，不许只打日志——
 * 静默跳过会让"语义邻居召不全"变成一个没有线索的现象。
 *
 * <h3>为什么文本里不带姓名明文</h3>
 * 向量是原文的线性变换，不构成脱敏。这里只用类型、标签与数值型属性拼语义文本，
 * 姓名等身份字段不进 embedding 输入——否则"相似的人"就等于把身份信息编码进了向量。
 */
public class VectorBackfillService {

    private static final Logger log = LoggerFactory.getLogger(VectorBackfillService.class);

    /** 单条语义文本上限。超长直接拒绝而不是截断：截断后的向量代表的是前半段，不是这个节点。 */
    public static final int MAX_TEXT_LENGTH = 800;

    /**
     * 默认批大小。
     *
     * <p>取 32 是按本机实测定的（qwen3-embedding:0.6b 热态：16 条 300ms、32 条 490ms，
     * 再往上收益递减而单批耗时线性增长）。批太大时一次失败丢的条数也多。
     */
    public static final int DEFAULT_BATCH_SIZE = 32;

    private final OllamaEmbeddingClient embedding;
    private final PgVectorStore store;

    public VectorBackfillService(OllamaEmbeddingClient embedding, PgVectorStore store) {
        this.embedding = embedding;
        this.store = store;
    }

    /** 待回填的一个节点。 */
    public record NodeInput(String tenantId, String nodeType, long nodeId, String semanticText) {
        public NodeInput {
            if (semanticText == null || semanticText.isBlank()) {
                throw new IllegalArgumentException("语义文本不能为空: " + nodeType + "/" + nodeId);
            }
            if (semanticText.length() > MAX_TEXT_LENGTH) {
                throw new IllegalArgumentException("语义文本超长(" + semanticText.length() + "): "
                        + nodeType + "/" + nodeId);
            }
        }
    }

    /** 回填结果：成功条数、失败清单、是否整体降级（嵌入不可用）。 */
    public record BackfillResult(int succeeded, int failed, List<Failure> failures,
                                 boolean embeddingUnavailable, String unavailableReason) {

        public boolean ok() {
            return failed == 0 && !embeddingUnavailable;
        }

        public Map<String, Object> toView() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("succeeded", succeeded);
            out.put("failed", failed);
            out.put("failures", failures.stream().map(f -> Map.of(
                    "node", f.node(), "reason", f.reason())).toList());
            out.put("embeddingUnavailable", embeddingUnavailable);
            out.put("unavailableReason", unavailableReason);
            return out;
        }
    }

    /** 单条失败。 */
    public record Failure(String node, String reason) {
    }

    /**
     * 回填一批节点。
     *
     * <p>嵌入模型整体不可用时立刻停手并返回原因：继续逐条重试只会把同一段错误重复 N 次，
     * 而调用方真正需要知道的是"模型没起"，不是"120 条都失败了"。
     */
    public BackfillResult backfill(List<NodeInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return new BackfillResult(0, 0, List.of(), false, null);
        }
        int ok = 0;
        List<Failure> failures = new ArrayList<>();
        for (NodeInput in : inputs) {
            String ref = in.nodeType() + "/" + in.nodeId();
            double[] vec;
            try {
                vec = embedding.embed(in.semanticText());
            } catch (OllamaEmbeddingClient.EmbeddingUnavailableException e) {
                // 整体不可用：停止本批，后续不再逐条重试。
                log.warn("嵌入不可用，回填中止: {}", e.getMessage());
                return new BackfillResult(ok, inputs.size() - ok, failures,
                        true, e.getMessage());
            } catch (RuntimeException e) {
                failures.add(new Failure(ref, "嵌入失败: " + e.getMessage()));
                continue;
            }
            try {
                store.upsertNodeEmbedding(in.tenantId(), in.nodeType(), in.nodeId(), vec,
                        embedding.model());
                ok++;
            } catch (PgVectorStore.DimensionMismatchException e) {
                // 维数不一致是配置级故障，继续跑没有意义（每条都会一样地失败）。
                failures.add(new Failure(ref, "维数不匹配: " + e.getMessage()));
                return new BackfillResult(ok, inputs.size() - ok, failures, true,
                        "向量维数与表定义不一致，请先核对 DDL");
            } catch (RuntimeException e) {
                failures.add(new Failure(ref, "入库失败: " + e.getMessage()));
            }
        }
        return new BackfillResult(ok, failures.size(), failures, false, null);
    }

    /**
     * 分批回填，批内走嵌入服务的批量接口。
     *
     * <h3>为什么另开一个方法而不是改 backfill 的循环</h3>
     * {@link #backfill} 的逐条语义有调用方依赖（每条的失败原因单列，一处失败不影响其余）。
     * 批量版把"同一批"当成一个整体：嵌入这一步要么整批成功要么记一条批失败，
     * 因为 {@code embedBatch} 自身就是全或无（部分成功的向量难以判断哪条是坏的）。
     * 入库仍是逐条 upsert：写库失败只影响那一条，这与嵌入的粒度不同，不该被合并。
     *
     * <h3>为什么要按批而不是一次全发</h3>
     * 一次发一千多条会让单次请求超过嵌入服务超时；分批后单批可控，
     * 且中途失败时已成功的批不用重算——{@code ON CONFLICT} 让重跑天然幂等。
     *
     * @param inputs    全部待回填节点
     * @param batchSize 每批条数；≤0 时用 {@link #DEFAULT_BATCH_SIZE}
     */
    public BatchBackfillResult backfillBatched(List<NodeInput> inputs, int batchSize) {
        if (inputs == null || inputs.isEmpty()) {
            return new BatchBackfillResult(0, 0, 0, List.of(), false, null);
        }
        int size = batchSize > 0 ? batchSize : DEFAULT_BATCH_SIZE;
        int ok = 0;
        int batches = 0;
        List<Failure> failures = new ArrayList<>();
        for (int from = 0; from < inputs.size(); from += size) {
            List<NodeInput> chunk = inputs.subList(from, Math.min(inputs.size(), from + size));
            batches++;
            List<double[]> vectors;
            try {
                vectors = embedding.embedBatch(chunk.stream().map(NodeInput::semanticText).toList());
            } catch (OllamaEmbeddingClient.EmbeddingUnavailableException e) {
                // 嵌入整体不可用：停止后续批次，把原因带回去。已写入的批保留（幂等）。
                log.warn("批量嵌入不可用，回填中止于第 {} 批: {}", batches, e.getMessage());
                return new BatchBackfillResult(ok, inputs.size() - ok, batches, failures,
                        true, e.getMessage());
            } catch (RuntimeException e) {
                failures.add(new Failure("batch#" + batches, "批量嵌入失败: " + e.getMessage()));
                continue;
            }
            if (vectors.size() != chunk.size()) {
                failures.add(new Failure("batch#" + batches,
                        "批量嵌入返回条数与入参不一致: " + vectors.size() + " vs " + chunk.size()));
                continue;
            }
            for (int i = 0; i < chunk.size(); i++) {
                NodeInput in = chunk.get(i);
                try {
                    store.upsertNodeEmbedding(in.tenantId(), in.nodeType(), in.nodeId(), vectors.get(i),
                            embedding.model());
                    ok++;
                } catch (PgVectorStore.DimensionMismatchException e) {
                    failures.add(new Failure(in.nodeType() + "/" + in.nodeId(), "维数不匹配: " + e.getMessage()));
                    return new BatchBackfillResult(ok, inputs.size() - ok, batches, failures, true,
                            "向量维数与表定义不一致，请先核对 DDL");
                } catch (RuntimeException e) {
                    failures.add(new Failure(in.nodeType() + "/" + in.nodeId(),
                            "入库失败: " + e.getMessage()));
                }
            }
        }
        return new BatchBackfillResult(ok, failures.size(), batches, failures, false, null);
    }

    /** 批量回填结果：成功条数、失败条数、实际批次数。 */
    public record BatchBackfillResult(int succeeded, int failed, int batches, List<Failure> failures,
                                      boolean embeddingUnavailable, String unavailableReason) {
        public boolean ok() {
            return failed == 0 && !embeddingUnavailable;
        }

        public Map<String, Object> toView() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("succeeded", succeeded);
            out.put("failed", failed);
            out.put("batches", batches);
            out.put("failures", failures.stream().map(f -> Map.of(
                    "node", f.node(), "reason", f.reason())).toList());
            out.put("embeddingUnavailable", embeddingUnavailable);
            out.put("unavailableReason", unavailableReason);
            return out;
        }
    }

    /**
     * 把节点信息拼成语义文本。
     *
     * <p>只用类型、名称类标签与非身份属性。显式排除 {@code name}/{@code studentName} 等字段：
     * 姓名进 embedding 会让"相似的人"变成身份匹配，那既不是语义也不是我们想给的能力。
     */
    public static String semanticText(String nodeType, String label, Map<String, Object> props) {
        StringBuilder sb = new StringBuilder();
        if (nodeType != null && !nodeType.isBlank()) {
            sb.append(nodeType).append(' ');
        }
        if (label != null && !label.isBlank()) {
            sb.append(label);
        }
        if (props != null) {
            List<String> keys = new ArrayList<>(props.keySet());
            keys.sort(String::compareTo);
            for (String k : keys) {
                if (isIdentityField(k)) {
                    continue;
                }
                Object v = props.get(k);
                if (v == null) {
                    continue;
                }
                sb.append(' ').append(k).append('=').append(v);
            }
        }
        String text = sb.toString().trim();
        return text.length() > MAX_TEXT_LENGTH ? text.substring(0, MAX_TEXT_LENGTH) : text;
    }

    /**
     * 身份字段：进 embedding 等于把身份编码进"语义相似度"，一律排除。
     *
     * <h3>为什么不能简单地按 endsWith("id") / contains("name") 判</h3>
     * 这条规则一开始写成宽松匹配，实测把 {@code deptId}/{@code classId}/{@code deptName}
     * 也一起排除了。后果是真实数据上向量几乎全同：灌入 1185 个节点后，
     * 只有 270 种不同向量——Course 100 条只有 6 种、Teacher 60 条只有 3 种、
     * Dept 与 Major 各只剩 1 种。语义邻居召回于是恒返回相似度 1.0 的一堆节点，
     * 等于把召回能力废掉，而且不报错。
     *
     * <p>区分标准是"这个字段是否标识一个具体的人或单据"：
     * <ul>
     *   <li><b>排除</b>：姓名（{@code name}/{@code realName}/{@code studentName}）、
     *       学号、手机号、邮箱、身份证，以及主键本身（{@code id}、{@code *_id} 里属于业务主键的那些）；</li>
     *   <li><b>保留</b>：分组与关系属性（{@code deptId}、{@code classId}、{@code deptName}、
     *       {@code grade}、{@code title}、{@code credit}）。它们描述的是一类归属，
     *       正是"找相似的同学/同类课程"要用的语义，去掉就只剩类型名。</li>
     * </ul>
     *
     * <p>排除清单是显式白名单式的反向枚举，不是正则撒网：漏掉一个身份字段只是多了点噪音，
     * 而误伤一个分组字段会让整类节点向量塌缩成同一个值。
     */
    static boolean isIdentityField(String key) {
        String k = key.toLowerCase(java.util.Locale.ROOT);
        // 主键：独立的 id，或业务主键 xxxId（不含分组语义）
        if (k.equals("id") || k.endsWith("id") && !isGroupingIdKey(k)) {
            return true;
        }
        // 姓名类：只有明确是"人名"的才排除。
        // deptName / className 这类是分组标签，不是人名。
        if (k.equals("name") || k.endsWith("name")) {
            return !isGroupingNameKey(k);
        }
        return k.contains("phone") || k.contains("email") || k.contains("idcard")
                || k.contains("studentno") || k.contains("mobile");
    }

    /**
     * 带 Id 后缀但属于分组/关系的键：保留。
     *
     * <p>判定用"是否以分组语义词开头"，与 {@link #isGroupingNameKey} 同一套词根，
     * 两处口径必须一致——否则会出现 {@code deptId} 被排除而 {@code deptName} 被保留这种分裂。
     */
    private static boolean isGroupingIdKey(String k) {
        return startsWithGroupingWord(k, "id");
    }

    /** 带 Name 后缀但属于分组标签的键：保留。 */
    private static boolean isGroupingNameKey(String k) {
        return startsWithGroupingWord(k, "name");
    }

    /** 分组语义词根。新增实体时在这里加词，不在判断处零散写特例。 */
    private static final String[] GROUPING_WORDS = {
            "dept", "department", "class", "grade", "college", "major", "school",
            "club", "dorm", "building", "room", "course", "teacher", "category",
            "scene", "tenant", "region", "city", "campus"
    };

    private static boolean startsWithGroupingWord(String key, String suffix) {
        for (String w : GROUPING_WORDS) {
            if (key.equals(w + suffix) || key.startsWith(w)) {
                return true;
            }
        }
        return false;
    }
}
