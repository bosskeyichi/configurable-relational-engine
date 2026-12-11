package com.campus.graph.service;

import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.algorithm.PageRankCalculator;
import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.GraphEdge;
import com.campus.graph.domain.GraphIds;
import com.campus.graph.domain.GraphNode;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.GraphView;
import com.campus.graph.dto.ReputationBoardVO;
import com.campus.graph.dto.ReputationVO;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.match.ReputationWeights;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 接单者信誉：用 PageRank 传播"谁被靠谱的需求方认可过"（docs/第四轮设计与候选落实.md §1）。
 *
 * <p><b>为什么要把边反转</b>：配置里 {@code ACCEPTS} 是 {@code worker -> task}，PageRank 沿出边流动，
 * 原样算得到的是"任务的热度"。反转成 {@code task -> worker} 后语义才是
 * "这个任务把信任投给了接过它的人"，权重也才会落到人身上。
 *
 * <p><b>三条防刷分约束</b>（缺一条都能刷）：
 * <ol>
 *   <li>只统计 {@code task.status=completed} 的接单段——发布与接单本身零成本，不履约不该涨分；</li>
 *   <li>同一 {@code (requesterId, workerId)} 对只计最近一段——挡住"走完流程的最小成本刷单"；</li>
 *   <li>边权取该任务的 {@code ratingScore}——低分履约传出去的信任更少。</li>
 * </ol>
 *
 * <p><b>冷启动</b>：PageRank 的基础项是 {@code (1-d)/N}，新接单者天然垫底，直接用会让第一次接单的人
 * 永远接不到第二单。因此做先验混合 {@code alpha*normalizedPageRank + (1-alpha)*prior}，
 * {@code alpha} 随证据数增长，证据够了才完全按传播分排。
 *
 * <p><b>两个分项独立</b>（项目负责人确认 K-01）：出参同时给 {@code ratingQuality}（评价质量分）与
 * {@code pagerankReputation}（被谁认可分），{@code reputation} 只作排序用的合成分。
 * 把两者合成一个数会让人分不清"活干得差"和"没人愿意再找你"，运营也就无法分别处置。
 */
@Service
public class ReputationService {

    private static final Logger log = LoggerFactory.getLogger(ReputationService.class);

    private static final String REL_ACCEPTS = "ACCEPTS";
    private static final String REL_PUBLISHES = "PUBLISHES";
    private static final String LABEL_WORKER = "Worker";
    private static final String LABEL_TASK = "Task";
    /**
     * 需求方节点必须一起载入：PUBLISHES 边两端都要在快照里才不会被丢掉，
     * 丢了就查不出任务由谁发布，(requester, worker) 去重会整体退化成按 worker 去重。
     */
    private static final String LABEL_REQUESTER = "Requester";

    /** 任务状态标记为完成的取值。写成常量而不是散在判断里：改口径只改一处。 */
    private static final String STATUS_COMPLETED = "completed";

    /** 单次计算的最大节点数，防止全图快照撑爆内存。与 AlgoService 的取法一致。 */
    private static final int MAX_SNAPSHOT_NODES = 200000;

    private final GraphStore graphStore;
    private final GraphSceneTypes sceneTypes;
    private final GraphProperties props;

    public ReputationService(GraphStore graphStore, GraphSceneTypes sceneTypes, GraphProperties props) {
        this.graphStore = graphStore;
        this.sceneTypes = sceneTypes;
        this.props = props;
    }

    /** 信誉榜：top 缺省取默认值，上限见 {@link ReputationWeights#MAX_TOP}。 */
    public ReputationBoardVO rank(Integer top) {
        List<ReputationVO> all = computeAll();
        int limit = normalizeTop(top);
        List<ReputationVO> page = all.size() > limit ? new ArrayList<>(all.subList(0, limit)) : all;
        return new ReputationBoardVO(ReputationWeights.SCORER, all.size(), page);
    }

    /** 单个接单者。查不到该 worker 节点时报 40002，不返回一个凭空的 0.5。 */
    public ReputationVO one(String workerId) {
        if (workerId == null || workerId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "workerId 不能为空");
        }
        List<ReputationVO> all = computeAll();
        String gid = workerGid(workerId);
        for (ReputationVO vo : all) {
            if (vo.getWorkerId().equals(gid)) {
                return vo;
            }
        }
        throw new BizException(ErrorCode.TARGET_NOT_FOUND, "接单者 " + workerId + " 不存在");
    }

    /**
     * 全量计算：构造快照 → 反转并筛选边 → 带权 PageRank → 先验混合 → 排序。
     *
     * <p>每次查询都重算，不落库：当前规模（演示千级节点）够用，且省掉了"结果过期多久算过期"
     * 这个没人愿意定时的口径。设计 §5 K-07 已登记这条取舍。
     */
    List<ReputationVO> computeAll() {
        Types types = resolveTypes();
        GraphSnapshot raw = graphStore.loadSnapshot(
                List.of(LABEL_WORKER, LABEL_TASK, LABEL_REQUESTER),
                List.of(REL_ACCEPTS, REL_PUBLISHES), MAX_SNAPSHOT_NODES);
        if (raw.nodeIdsOfType(LABEL_WORKER).isEmpty()) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY);
        }

        Map<String, Map<String, Object>> attrs = new LinkedHashMap<>();
        for (String id : raw.getNodeIds()) {
            attrs.put(id, raw.getAttributes(id));
        }

        // 1) 任务 -> 需求方：用于 (requester, worker) 去重
        Map<String, String> requesterOfTask = new LinkedHashMap<>();
        for (GraphSnapshot.Edge e : raw.getEdges()) {
            if (REL_PUBLISHES.equalsIgnoreCase(e.type)) {
                requesterOfTask.put(e.target, e.source);
            }
        }

        // 2) 收集有效接单段：已完成 + 最近一段
        Map<String, Acceptance> latest = new LinkedHashMap<>();
        for (GraphSnapshot.Edge e : raw.getEdges()) {
            if (!REL_ACCEPTS.equalsIgnoreCase(e.type)) {
                continue;
            }
            String worker = e.source;
            String task = e.target;
            if (!STATUS_COMPLETED.equalsIgnoreCase(statusOf(attrs.get(task)))) {
                continue;
            }
            String requester = requesterOfTask.getOrDefault(task, "");
            String pairKey = requester + "|" + worker;
            Acceptance candidate = new Acceptance(task, worker, ratingOf(attrs.get(task)));
            Acceptance current = latest.get(pairKey);
            if (current == null || candidate.compareTo(current) > 0) {
                latest.put(pairKey, candidate);
            }
        }

        // 3) 反转成 task -> worker 并赋权
        Reversed reversed = buildReversed(raw, attrs, latest);
        GraphSnapshot graph = reversed.graph;
        Map<String, Double> edgeWeights = reversed.edgeWeights;
        Map<String, Integer> evidenceByWorker = reversed.evidenceByWorker;
        int keptSegments = reversed.segmentCount;

        // 4) 带权 PageRank。没有有效接单段时不做除法，统一给先验分。
        Map<String, Double> pagerank = new LinkedHashMap<>();
        if (graph.edgeCount() > 0) {
            GraphProperties.Algo algo = props.getAlgo();
            pagerank = PageRankCalculator.compute(graph, REL_ACCEPTS,
                    algo.getPagerankDamping(), algo.getPagerankIterations(), algo.getPagerankTolerance(),
                    edgeWeights);
        }
        double maxPagerank = 0d;
        for (String workerId : raw.nodeIdsOfType(LABEL_WORKER)) {
            maxPagerank = Math.max(maxPagerank, pagerank.getOrDefault(workerId, 0d));
        }

        // 5) 评价质量分：有效履约段的评价分均值（同一接单者可能来自多个需求方）。
        // 与传播分分开算：这一项只看"活干得怎么样"，不看"谁来找你"。
        Map<String, Double> ratingSumByWorker = new LinkedHashMap<>();
        for (Acceptance a : latest.values()) {
            ratingSumByWorker.merge(a.worker, a.weight, Double::sum);
        }

        List<ReputationVO> out = new ArrayList<>();
        for (String workerId : raw.nodeIdsOfType(LABEL_WORKER)) {
            Map<String, Object> workerAttrs = attrs.getOrDefault(workerId, Map.of());
            double rawScore = pagerank.getOrDefault(workerId, 0d);
            int evidence = evidenceByWorker.getOrDefault(workerId, 0);
            double normalized = maxPagerank > 0d ? rawScore / maxPagerank : 0d;
            double alpha = Math.min(1d, evidence / ReputationWeights.EVIDENCE_SATURATION);
            double reputation = alpha * normalized + (1d - alpha) * ReputationWeights.PRIOR;
            // 评价质量分与传播分是两个独立口径，各自缺数据时都取先验中性值，不互相顶替
            double ratingQuality = evidence == 0 ? ReputationWeights.PRIOR
                    : clamp01(ratingSumByWorker.getOrDefault(workerId, 0d) / evidence);
            String name = stringOf(workerAttrs.get("name"));
            out.add(new ReputationVO(workerId, name == null || name.isBlank() ? workerId : name,
                    round(reputation, 4), round(ratingQuality, 4), round(normalized, 4),
                    round(rawScore, 6), evidence,
                    evidence < ReputationWeights.COLD_START_THRESHOLD, ReputationWeights.SCORER,
                    reasons(evidence, workerAttrs, alpha, normalized, ratingQuality)));
        }

        out.sort(Comparator.comparingDouble(ReputationVO::getReputation).reversed()
                .thenComparing(ReputationVO::getWorkerId, ReputationService::compareWorkerId));
        log.info("信誉传播计算完成 worker={} 有效接单段={} scorer={}",
                out.size(), keptSegments, ReputationWeights.SCORER);
        return out;
    }

    /**
     * 把 ACCEPTS 反转成 task -> worker 并给每条边赋权（权重取任务评价分）。
     *
     * <p>单独抽出来是为了让"权重是否真的按评价分取到了"可以被直接断言：
     * PageRank 会按出边权重归一，出度为 1 时权重被自身抵消，光看最终分数看不出这一步有没有生效。
     */
    Reversed buildReversed(GraphSnapshot raw, Map<String, Map<String, Object>> attrs,
                           Map<String, Acceptance> latest) {
        GraphSnapshot graph = new GraphSnapshot();
        for (String workerId : raw.nodeIdsOfType(LABEL_WORKER)) {
            graph.addNode(workerId, LABEL_WORKER, attrs.get(workerId));
        }
        Map<String, Double> edgeWeights = new LinkedHashMap<>();
        Map<String, Integer> evidenceByWorker = new LinkedHashMap<>();
        Set<String> taskNodes = new LinkedHashSet<>();
        List<Acceptance> kept = new ArrayList<>(latest.values());
        kept.sort(Comparator.comparing((Acceptance a) -> a.task).thenComparing(a -> a.worker));
        for (Acceptance a : kept) {
            if (taskNodes.add(a.task)) {
                GraphNode taskNode = new GraphNode(a.task, LABEL_TASK, a.task);
                taskNode.setProps(attrs.getOrDefault(a.task, Map.of()));
                graph.addNode(a.task, LABEL_TASK, taskNode.getProps());
            }
            graph.addEdge(a.task, a.worker, REL_ACCEPTS);
            edgeWeights.put(a.task + "|" + a.worker, a.weight);
            evidenceByWorker.merge(a.worker, 1, Integer::sum);
        }
        return new Reversed(graph, edgeWeights, evidenceByWorker, kept.size());
    }

    /** 反转后的图与配套权重。package-private 供单测直接核对映射。 */
    record Reversed(GraphSnapshot graph, Map<String, Double> edgeWeights,
                    Map<String, Integer> evidenceByWorker, int segmentCount) {
    }

    /** 理由逐条对应实际取值，不给模板句；数值与出参字段同源。 */
    private List<String> reasons(int evidence, Map<String, Object> attrs, double alpha,
                                 double normalized, double ratingQuality) {
        List<String> reasons = new ArrayList<>();
        if (evidence == 0) {
            reasons.add("暂无已完成履约，按中性先验计分");
        } else {
            reasons.add(evidence + " 次有效履约");
        }
        // 两个分项各给一条，数值直接取自出参字段，避免理由与分数各说各话
        reasons.add("评价质量分 " + String.format(java.util.Locale.ROOT, "%.2f", ratingQuality));
        reasons.add("被认可分 " + String.format(java.util.Locale.ROOT, "%.2f", normalized));
        Double rating = numeric(attrs.get("ratingScore"));
        if (rating != null) {
            reasons.add("平均评价 " + String.format(java.util.Locale.ROOT, "%.1f", rating));
        }
        if (alpha >= 1d) {
            reasons.add("证据已饱和，完全按传播分排序");
        } else if (evidence > 0) {
            reasons.add("证据 " + evidence + "/" + (int) ReputationWeights.EVIDENCE_SATURATION
                    + "，传播分权重 " + String.format(java.util.Locale.ROOT, "%.2f", alpha));
        }
        Double acceptCount = numeric(attrs.get("acceptCount"));
        if (acceptCount != null && acceptCount > 0) {
            reasons.add("累计接单 " + acceptCount.intValue());
        }
        return reasons;
    }

    /** 任务状态：读属性值；缺失返回 null，由调用方当作"未完成"处理（宁可少算不可错算）。 */
    private String statusOf(Map<String, Object> taskAttrs) {
        if (taskAttrs == null) {
            return null;
        }
        String status = stringOf(taskAttrs.get("status"));
        return status == null || status.isBlank() ? null : status;
    }

    /** 任务评价分：缺失或非法按中性值，不按 0——0 分会让新建任务把接单者的分拖到底。 */
    private double ratingOf(Map<String, Object> taskAttrs) {
        Double rating = taskAttrs == null ? null : numeric(taskAttrs.get("ratingScore"));
        if (rating == null) {
            return ReputationWeights.PRIOR;
        }
        return Math.max(0d, Math.min(1d, rating));
    }

    private Types resolveTypes() {
        GraphTypeCatalog catalog = sceneTypes == null ? GraphTypeCatalog.ofEnums() : sceneTypes.catalog();
        GraphTypeRef worker = catalog.byLabel(LABEL_WORKER).orElse(null);
        GraphTypeRef task = catalog.byLabel(LABEL_TASK).orElse(null);
        if (worker == null || task == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "当前场景 " + catalog.sceneId()
                    + " 不提供信誉传播：缺少 " + LABEL_WORKER + "/" + LABEL_TASK + " 类型，可选 " + catalog.labels());
        }
        return new Types(worker, task);
    }

    private String workerGid(String workerId) {
        String raw = workerId.trim();
        if (raw.contains(":")) {
            return raw;
        }
        return resolveTypes().worker.globalId(raw);
    }

    private int normalizeTop(Integer top) {
        int value = top == null ? ReputationWeights.DEFAULT_TOP : top;
        return Math.max(1, Math.min(ReputationWeights.MAX_TOP, value));
    }

    private static String stringOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Double numeric(Object value) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static double clamp01(double v) {
        return Math.max(0d, Math.min(1d, v));
    }

    private static double round(double v, int digits) {
        double factor = Math.pow(10, digits);
        return Math.round(v * factor) / factor;
    }

    /** workerId 升序：纯数字按数值比，其余按字典序，保证同分顺序稳定。 */
    static int compareWorkerId(String a, String b) {
        String ra = rawId(a);
        String rb = rawId(b);
        try {
            return Long.compare(Long.parseLong(ra), Long.parseLong(rb));
        } catch (NumberFormatException e) {
            return String.valueOf(ra).compareTo(String.valueOf(rb));
        }
    }

    /** 裸业务主键：先剥租户前缀再剥类型前缀，两步顺序不能反。 */
    static String rawId(String id) {
        if (id == null) {
            return null;
        }
        String tenantFree = GraphIds.stripTenant(id);
        int idx = tenantFree.indexOf(':');
        return (idx < 0 ? id : id.substring(idx + 1)).trim();
    }

    /** 类型目录里解析出的两类实体。 */
    private record Types(GraphTypeRef worker, GraphTypeRef task) {
    }

    /**
     * 一条计入的接单段。
     *
     * <p>去重取"最近一段"需要可比的大小：用任务 id 兜底比较——同一对 (requester, worker) 下
     * 任务 id 越大视为越新，因为 id 由发布顺序递增（无时间戳可用时这是唯一稳定的次序）。
     */
    record Acceptance(String task, String worker, double weight) implements Comparable<Acceptance> {

        @Override
        public int compareTo(Acceptance other) {
            return compareTaskId(task, other.task);
        }

        private static int compareTaskId(String a, String b) {
            try {
                return Long.compare(Long.parseLong(rawId(a)), Long.parseLong(rawId(b)));
            } catch (NumberFormatException e) {
                return String.valueOf(a).compareTo(String.valueOf(b));
            }
        }
    }
}
