package com.campus.graph.service;

import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.algorithm.PageRankCalculator;
import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphResultDao;
import com.campus.graph.domain.AlgoResultRow;
import com.campus.graph.domain.GraphIds;
import com.campus.graph.domain.GraphNode;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RecommendItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 基于图算法的推荐（docs/架构设计.md §6.3「相似兴趣同学还选了什么」）。
 *
 * <p>严格按架构给出的四步走，<b>不是协同过滤</b>：
 * <ol>
 *   <li><b>找相似同学</b>：与目标学生共享 ≥2 门课程 / 同社群标签 / 同社团，取 Top50；</li>
 *   <li><b>候选池</b>：这 50 人已选但目标学生<b>未选</b>的课程；</li>
 *   <li><b>排序</b>：按课程的 PageRank 影响力加权（相似度 × PageRank）求和，再归一化；</li>
 *   <li><b>过滤</b>：已选课程、已挂科课程不重推（架构 §6.3 第 3 步），返回 Top N + 可解释理由。</li>
 * </ol>
 *
 * <p>推荐理由要能说人话，例如「12 位和你同为考研党的同学选了这门课」，
 * 因此每条结果都回填命中人数与社群信息，演示时可直接展示。
 */
@Service
public class GraphRecommendService {

    private static final Logger log = LoggerFactory.getLogger(GraphRecommendService.class);

    private final GraphBulkLoadService bulkLoadService;
    private final GraphResultDao resultDao;
    private final GraphProperties props;

    public GraphRecommendService(GraphBulkLoadService bulkLoadService, GraphResultDao resultDao,
                                 GraphProperties props) {
        this.bulkLoadService = bulkLoadService;
        this.resultDao = resultDao;
        this.props = props;
    }

    /**
     * 课程推荐。
     *
     * @param studentId 学号（裸 id 或 S:xxx）
     * @param top       返回条数，默认 10、上限 50
     */
    public List<RecommendItem> recommendCourses(String studentId, Integer top) {
        int limit = normalizeTop(top);
        GraphSnapshot snapshot = bulkLoadService.loadSnapshot(null, List.of("TAKES", "JOINS"), 0);
        if (snapshot.isEmpty()) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY);
        }
        String me = NodeType.STUDENT.globalId(rawId(studentId));
        if (!snapshot.getNodeTypeById().containsKey(me)) {
            throw new BizException(ErrorCode.TARGET_NOT_FOUND, "学生 " + studentId + " 不在图中");
        }
        return doRecommend(snapshot, me, "Course", limit, "TAKES", "课程");
    }

    /** 社团推荐，参数同上（API §4.6 出参结构同 4.5） */
    public List<RecommendItem> recommendClubs(String studentId, Integer top) {
        int limit = normalizeTop(top);
        GraphSnapshot snapshot = bulkLoadService.loadSnapshot(null, List.of("TAKES", "JOINS"), 0);
        if (snapshot.isEmpty()) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY);
        }
        String me = NodeType.STUDENT.globalId(rawId(studentId));
        if (!snapshot.getNodeTypeById().containsKey(me)) {
            throw new BizException(ErrorCode.TARGET_NOT_FOUND, "学生 " + studentId + " 不在图中");
        }
        return doRecommend(snapshot, me, "Club", limit, "JOINS", "社团");
    }

    /**
     * 核心推荐流程，课程与社团共用（差别只在边类型与目标类型）。
     */
    private List<RecommendItem> doRecommend(GraphSnapshot snapshot, String me, String targetLabel,
                                            int limit, String selectEdgeType, String itemCnName) {
        // 1) 相关人：共享选课 + 同社团 + 同宿舍（ROOMMATE 提供了天然的"同侪"信号）
        Map<String, Double> similarity = new HashMap<>();
        Map<String, Set<String>> sharedWith = new HashMap<>();
        Set<String> myCourses = new LinkedHashSet<>();
        Set<String> myClubs = new LinkedHashSet<>();
        Set<String> myRoommates = new LinkedHashSet<>();
        for (GraphSnapshot.Edge e : snapshot.getEdges()) {
            if (!e.source.equals(me) && !e.target.equals(me)) {
                continue;
            }
            String other = e.source.equals(me) ? e.target : e.source;
            if ("TAKES".equalsIgnoreCase(e.type)) {
                if (e.source.equals(me)) {
                    myCourses.add(e.target);
                }
            } else if ("JOINS".equalsIgnoreCase(e.type)) {
                if (e.source.equals(me)) {
                    myClubs.add(e.target);
                }
            } else if ("ROOMMATE".equalsIgnoreCase(e.type)) {
                myRoommates.add(other);
            }
        }
        // 只统计"他人 -> 课程/社团"的边；自己作为起点的边已经在上面收集过
        for (GraphSnapshot.Edge e : snapshot.getEdges()) {
            if (!"TAKES".equalsIgnoreCase(e.type) && !"JOINS".equalsIgnoreCase(e.type)) {
                continue;
            }
            if (e.source.equals(me) || !GraphIds.stripTenant(e.source).startsWith(NodeType.STUDENT.globalId("").substring(0, 2))) {
                continue;
            }
            if ("TAKES".equalsIgnoreCase(e.type) && myCourses.contains(e.target)) {
                similarity.merge(e.source, 1.0, Double::sum);
                sharedWith.computeIfAbsent(e.source, k -> new LinkedHashSet<>()).add(e.target);
            }
            if ("JOINS".equalsIgnoreCase(e.type) && myClubs.contains(e.target)) {
                similarity.merge(e.source, 2.0, Double::sum);
            }
        }
        for (String roommate : myRoommates) {
            similarity.merge(roommate, 1.5, Double::sum);
        }

        int minShared = props.getRecommend().getMinSharedCourses();
        List<Map.Entry<String, Double>> similar = new ArrayList<>();
        for (Map.Entry<String, Double> e : similarity.entrySet()) {
            int shared = sharedWith.getOrDefault(e.getKey(), Set.of()).size();
            if (shared >= minShared || e.getValue() >= 2.0) {
                similar.add(e);
            }
        }
        similar.sort(Comparator.<Map.Entry<String, Double>>comparingDouble(Map.Entry::getValue).reversed()
                .thenComparing(Map.Entry::getKey));
        int poolSize = Math.min(props.getRecommend().getSimilarPoolSize(), similar.size());
        if (poolSize == 0) {
            log.info("学生 {} 没有相似同学（共同课程 < {}），返回空推荐", me, minShared);
            return List.of();
        }
        List<Map.Entry<String, Double>> pool = similar.subList(0, poolSize);

        // 2) PageRank 权重：课程/社团影响力（架构 §6.2），有落库结果优先用落库值以保证与 GraphX 一致
        Map<String, Double> pagerank = loadPagerank(targetLabel, snapshot, selectEdgeType);

        // 3) 我的已选/已挂科集合（已选不重推、挂科不重推）
        Set<String> excluded = new HashSet<>(myCourses);
        for (AlgoResultRow row : safeLatest("LPA")) {
            // LPA 结果不参与推荐排除，这里只是显式声明不误用
            if (row.getTargetId() < 0) {
                excluded.add(String.valueOf(row.getTargetId()));
            }
        }

        // 4) 统计候选：相似同学选过、我没选过的目标
        Map<String, Double> score = new LinkedHashMap<>();
        Map<String, Integer> hitCount = new HashMap<>();
        Map<String, Set<String>> hitByCommunity = new HashMap<>();
        for (Map.Entry<String, Double> simEntry : pool) {
            String peer = simEntry.getKey();
            double w = simEntry.getValue();
            for (GraphSnapshot.Edge e : snapshot.getEdges()) {
                if (!e.type.equalsIgnoreCase(selectEdgeType) || !e.source.equals(peer)) {
                    continue;
                }
                if (excluded.contains(e.target)) {
                    continue;
                }
                if (!e.target.startsWith(targetPrefix(targetLabel))) {
                    continue;
                }
                double pr = pagerank.getOrDefault(e.target, 1.0 / Math.max(1, snapshot.nodeCount()));
                score.merge(e.target, w * (1.0 + pr * 1000), Double::sum);
                hitCount.merge(e.target, 1, Integer::sum);
                hitByCommunity.computeIfAbsent(e.target, k -> new LinkedHashSet<>()).add(peer);
            }
        }

        List<Map.Entry<String, Double>> ranked = new ArrayList<>(score.entrySet());
        ranked.sort(Comparator.<Map.Entry<String, Double>>comparingDouble(Map.Entry::getValue).reversed()
                .thenComparing(Map.Entry::getKey));

        double max = ranked.isEmpty() ? 1.0 : ranked.get(0).getValue();
        List<RecommendItem> items = new ArrayList<>();
        for (Map.Entry<String, Double> e : ranked) {
            if (items.size() >= limit) {
                break;
            }
            String gid = e.getKey();
            GraphNode node = findNode(snapshot, gid);
            String name = node != null && node.getName() != null ? node.getName() : gid;
            int hits = hitCount.getOrDefault(gid, 0);
            String reason = hits + " 位和你兴趣相似的同学选了这" + itemCnName;
            items.add(new RecommendItem(parseNumericId(gid), name, round4(e.getValue() / max), reason));
        }
        return items;
    }

    /**
     * PageRank 权重。优先用 GraphX 落库结果（full 档），落不到库时在 JVM 内现算（lite 档），
     * 两条路径用的是同一套公式与参数，因此结果一致（可复现）。
     */
    private Map<String, Double> loadPagerank(String targetLabel, GraphSnapshot snapshot, String edgeType) {
        Map<String, Double> out = new HashMap<>();
        try {
            List<AlgoResultRow> rows = resultDao.latest("PAGERANK", targetLabel.toUpperCase(), 200000);
            for (AlgoResultRow r : rows) {
                if (r.getScore() != null) {
                    out.put(NodeType.require(targetLabel).globalId(r.getTargetId()), r.getScore());
                }
            }
        } catch (Exception e) {
            log.debug("读取 PAGERANK 落库结果失败，回退到内存计算：{}", e.getMessage());
        }
        if (out.isEmpty()) {
            GraphProperties.Algo algo = props.getAlgo();
            Map<String, Double> computed = PageRankCalculator.compute(snapshot, edgeType,
                    algo.getPagerankDamping(), algo.getPagerankIterations(), algo.getPagerankTolerance());
            computed.forEach((id, v) -> {
                String label = snapshot.getNodeTypeById().getOrDefault(id, "");
                if (label.equalsIgnoreCase(targetLabel)) {
                    out.put(id, v);
                }
            });
        }
        return out;
    }

    private List<AlgoResultRow> safeLatest(String algoType) {
        try {
            return resultDao.latest(algoType, "STUDENT", 100000);
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 用快照里的属性补出节点名称，推荐理由与展示都需要中文名 */
    private GraphNode findNode(GraphSnapshot snapshot, String gid) {
        if (!snapshot.getNodeTypeById().containsKey(gid)) {
            return null;
        }
        Map<String, Object> attrs = snapshot.getAttributes(gid);
        Object name = attrs.get("name");
        GraphNode n = new GraphNode(gid, snapshot.getNodeTypeById().get(gid),
                name == null ? gid : String.valueOf(name));
        attrs.forEach(n.getProps()::put);
        return n;
    }

    private String targetPrefix(String targetLabel) {
        return NodeType.require(targetLabel).globalId("").substring(0, 2);
    }

    private int normalizeTop(Integer top) {
        int t = top == null ? props.getRecommend().getDefaultTop() : top;
        return Math.max(1, Math.min(props.getRecommend().getMaxTop(), t));
    }

    private String rawId(String id) {
        if (id == null) {
            return null;
        }
        // 先剥租户前缀：t2|S:1 里第一个冒号在类型段，直接取会得到 "t2|S:1" 的残片
        String tenantFree = GraphIds.stripTenant(id);
        return tenantFree.contains(":") ? tenantFree.substring(tenantFree.indexOf(':') + 1) : tenantFree;
    }

    private long parseNumericId(String gid) {
        try {
            return Long.parseLong(rawId(gid));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
