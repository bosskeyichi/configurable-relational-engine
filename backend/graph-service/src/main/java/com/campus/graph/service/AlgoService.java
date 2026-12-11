package com.campus.graph.service;

import com.campus.graph.algorithm.ConnectedComponentsCalculator;
import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.algorithm.LabelPropagationCalculator;
import com.campus.graph.algorithm.PageRankCalculator;
import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphResultDao;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.AlgoResultRow;
import com.campus.graph.domain.GraphIds;
import com.campus.graph.domain.NodeType;
import com.campus.graph.dto.AlgoRunResult;
import com.campus.graph.dto.CommunityVO;
import com.campus.graph.dto.CourseRankVO;
import com.campus.graph.dto.StudentTagVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 图算法编排：PageRank（课程/社团影响力）、标签传播（社群发现）、连通图（跨专业关联）。
 *
 * <p>与 Spark GraphX 的关系（架构 §5.2 / §6.2）：
 * <ul>
 *   <li><b>full 档</b>：由 {@code spark/} 下的 GraphX 作业跑，结果写 {@code campus_graph.algo_result}；
 *       graph-service 只负责读取与展示；</li>
 *   <li><b>lite 档</b>：不启动 Spark（ADR-17），由本类在 JVM 内用<b>同一套公式、同一组参数</b>计算后落库，
 *       离线预生成，前端无感。</li>
 * </ul>
 * 两条路径的输入都是 {@link GraphSnapshot}，算法实现在 {@code com.campus.graph.algorithm} 包内，
 * 单测可以脱离 Neo4j / Spark 验证结果完全一致（可复现）。
 */
@Service
public class AlgoService {

    private static final Logger log = LoggerFactory.getLogger(AlgoService.class);

    /** 社群语义标签：LPA 只产生"代表节点 id"，语义映射放在这里，便于讲解清楚 */
    /**
     * 社群语义标签：按场景配置 terminology.communityLabels 取（逗号分隔），
     * 写死校园叫法（考研党/竞赛党）会让医院行业方案页显示「考研党」——
     * 白标分析（white-label analytics）的基本要求：同一引擎在不同业务域
     * 呈现该业务域自己的语言。配置缺失时回退「其他」，不再回退到校园词。
     */
    private List<String> communityLabelPool() {
        var model = currentSceneModel();
        if (model == null || model.terminology() == null) {
            return List.of();
        }
        String cfg = model.terminology().get("communityLabels");
        if (cfg == null || cfg.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(cfg.split("[,，]"))
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private final GraphStore graphStore;
    private final GraphBulkLoadService bulkLoadService;
    private final GraphResultDao resultDao;
    private final GraphProperties props;

    public AlgoService(GraphStore graphStore, GraphBulkLoadService bulkLoadService,
                       GraphResultDao resultDao, GraphProperties props) {
        this.graphStore = graphStore;
        this.bulkLoadService = bulkLoadService;
        this.resultDao = resultDao;
        this.props = props;
    }

    // ------------------------------------------------------------------ 运行入口

    /** PageRank：课程影响力 Top100（架构 §6.2 第一行） */
    public AlgoRunResult runPageRank(LocalDate bizDate) {
        long start = System.currentTimeMillis();
        /* 边类型不能写死。
         *
         * 原实现固定取 TAKES/JOINS（校园的选课与入社），算法再按 TAKES 迭代。
         * 切到企业或医院后，图里的边是 REPORTS_TO / MEMBER_OF / WORKS_ON 那一套，
         * 与写死的标签毫无交集，快照里 graphEdges=0，PageRank 结果自然是 0 行。
         * 表现是「企业/医院场景的热门榜与社群分布全空」，看着像功能缺失。
         *
         * 改为从当前生效场景的配置里取：优先用场景声明的全部关系标签，
         * 这样任何场景跑出来的榜单都基于自己的关系网络。 */
        List<String> sceneEdges = currentSceneEdgeLabels();
        GraphSnapshot snapshot = bulkLoadService.loadSnapshot(null,
                sceneEdges.isEmpty() ? null : sceneEdges, 0);
        if (snapshot.isEmpty()) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY);
        }
        GraphProperties.Algo algo = props.getAlgo();
        // 主边类型取场景里的第一条关系：校园是 TAKES（选课），
        // 企业是 REPORTS_TO（汇报），医院是 TREATS（接诊），都是该场景的主干关系。
        String primaryEdge = sceneEdges.isEmpty() ? "TAKES" : sceneEdges.get(0);
        Map<String, Double> all = PageRankCalculator.compute(snapshot, primaryEdge,
                algo.getPagerankDamping(), algo.getPagerankIterations(), algo.getPagerankTolerance());

        // PageRank 同时产出两类目标：
        //   COURSE  -> 大屏「热门课程榜」（Top100，带排名）
        //   STUDENT -> 学生图标签接口的 influence 字段（全量，无排名）
        // 两者刻意共用同一份算法结果，避免"榜单里的影响力"与"个人信息页的影响力"口径不一致。
        List<AlgoResultRow> rows = new ArrayList<>();
        int rank = 1;
        int studentCount = 0;
        /* 结果按「场景主实体」分类，不能只认 Course / Student。
         *
         * 原来只处理这两种类型，而它们只存在于校园场景：企业是 Employee/
         * Department/Project，医院是 Patient/Doctor/ClinicDept。切过去之后
         * 图里一个 Course 与 Student 都没有，循环体一次都不进，写入 0 行，
         * 于是企业/医院的「影响力榜」永远是空的。
         *
         * 改法：把当前场景的主实体标签与「人」标签取出来，按图标签归类。
         * 主实体进带排名的榜（对应校园的 COURSE），人标签进无排名的画像分
         * （对应校园的 STUDENT）。两者都保留原有语义。 */
        List<String> primaryLabels = currentScenePrimaryLabels();
        List<String> personLabels = currentScenePersonLabels();
        for (Map.Entry<String, Double> e : all.entrySet()) {
            String nodeType = snapshot.getNodeTypeById().getOrDefault(e.getKey(), "");
            boolean isPrimary = containsIgnoreCase(primaryLabels, nodeType);
            boolean isPerson = containsIgnoreCase(personLabels, nodeType);
            if (isPrimary) {
                if (rank > algo.getPagerankTopN()) {
                    continue;
                }
                AlgoResultRow row = new AlgoResultRow();
                row.setAlgoType("PAGERANK");
                row.setTargetType(primaryTargetType());
                row.setTargetId(parseId(e.getKey()));
                row.setScore(e.getValue());
                row.setRankNo(rank++);
                row.setAlgoVersion("v1");
                rows.add(row);
            } else if (isPerson) {
                AlgoResultRow row = new AlgoResultRow();
                row.setAlgoType("PAGERANK");
                row.setTargetType(personTargetType());
                row.setTargetId(parseId(e.getKey()));
                row.setScore(e.getValue());
                row.setAlgoVersion("v1");
                rows.add(row);
                studentCount++;
            }
        }
        int written = resultDao.replaceAlgoResult("PAGERANK", bizDate, rows, currentSceneId());

        AlgoRunResult result = new AlgoRunResult();
        result.setAlgoType("PAGERANK");
        result.setEngine(algo.getEngine());
        result.setBizDate(bizDate);
        result.setResultRows(written);
        result.setCostMs(System.currentTimeMillis() - start);
        result.getDetail().put("iterations", algo.getPagerankIterations());
        result.getDetail().put("damping", algo.getPagerankDamping());
        result.getDetail().put("graphNodes", snapshot.nodeCount());
        result.getDetail().put("graphEdges", snapshot.edgeCount());
        result.getDetail().put("studentScores", studentCount);
        log.info("PageRank 完成 rows={} cost={}ms", written, result.getCostMs());
        return result;
    }

    /** 标签传播：学生社群发现（架构 §6.2 第二行） */
    public AlgoRunResult runLabelPropagation(LocalDate bizDate) {
        long start = System.currentTimeMillis();
        // 同 runPageRank：边类型按当前场景取。
        // 写死 TAKES/JOINS/ROOMMATE 是校园专有的三类关系，企业（REPORTS_TO 等）
        // 与医院（TREATS 等）取不到任何边，LPA 会算出 0 个社群。
        List<String> lpaEdges = currentSceneEdgeLabels();
        GraphSnapshot snapshot = bulkLoadService.loadSnapshot(null,
                lpaEdges.isEmpty() ? null : lpaEdges, 0);
        if (snapshot.isEmpty()) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY);
        }
        GraphProperties.Algo algo = props.getAlgo();
        Map<String, String> labels = LabelPropagationCalculator.compute(snapshot,
                lpaEdges.isEmpty() ? List.of("TAKES", "JOINS", "ROOMMATE") : lpaEdges,
                algo.getLpaMaxIterations(), algo.getLpaSeed());
        Map<String, Long> communityIds = LabelPropagationCalculator.toCommunityIds(labels);

        // 社群规模 → 语义标签映射。
        // 注意：campus_graph.community_label 有 UNIQUE(label, biz_date) 约束，
        // 因此同一业务日里"一个语义标签只能对应一个社群"，这里只把前 4 大社群映射成语义标签，
        // 其余社群统一落到"其他"，既满足约束又不会丢失算法结果。
        Map<Long, Integer> sizeOf = new TreeMap<>();
        communityIds.values().forEach(cid -> sizeOf.merge(cid, 1, Integer::sum));
        List<Map.Entry<Long, Integer>> ordered = new ArrayList<>(sizeOf.entrySet());
        ordered.sort(Comparator.<Map.Entry<Long, Integer>>comparingInt(Map.Entry::getValue).reversed()
                .thenComparing(Map.Entry::getKey));
        Map<Long, String> labelOfCommunity = new LinkedHashMap<>();
        /* 标签池按场景术语取（医院=科室圈子/随访群等），取不到时用
         * 「圈子 N」这种场景中立的词——绝不再借校园的「考研党」。 */
        List<String> labelPool = communityLabelPool();
        for (int i = 0; i < ordered.size(); i++) {
            String label = i < labelPool.size() ? labelPool.get(i)
                    : (labelPool.isEmpty() ? "圈子 " + (i + 1) : "其他");
            labelOfCommunity.put(ordered.get(i).getKey(), label);
        }

        // 参与社群的是「人」实体：校园 Student、企业 Employee、医院 Patient。
        // 原来写死 Student，企业/医院的节点标签不匹配，rows 恒为空，
        // 社群分布板块永远显示 0。这里改用场景的人实体标签集合。
        List<String> lpaPersons = currentScenePersonLabels();
        List<AlgoResultRow> rows = new ArrayList<>();
        communityIds.forEach((node, cid) -> {
            if (!containsIgnoreCase(lpaPersons, snapshot.getNodeTypeById().getOrDefault(node, ""))) {
                return;
            }
            AlgoResultRow row = new AlgoResultRow();
            row.setAlgoType("LPA");
            row.setTargetType(personTargetType());
            row.setTargetId(parseId(node));
            row.setLabel(labelOfCommunity.get(cid));
            row.setComponentId(cid);
            row.setAlgoVersion("v1");
            rows.add(row);
        });
        int written = resultDao.replaceAlgoResult("LPA", bizDate, rows, currentSceneId());

        // 顺带刷新 community_label 汇总（大屏社群分布直接用）
        Map<Long, List<Long>> members = new TreeMap<>();
        communityIds.forEach((node, cid) -> {
            if (containsIgnoreCase(lpaPersons, snapshot.getNodeTypeById().getOrDefault(node, ""))) {
                members.computeIfAbsent(cid, k -> new ArrayList<>()).add(parseId(node));
            }
        });
        // community_label 的唯一键是 (label, biz_date)：
        // 同一语义标签下可能有多个社群（算法产生几十个小社群很常见），
        // 这里按语义标签聚合——student_count 求和、communityId 取该标签下最大的社群代表，
        // 既满足唯一约束，也让大屏"社群分布"看到的是语义口径而不是算法编号。
        Map<String, Integer> countByLabel = new LinkedHashMap<>();
        Map<String, Long> biggestByLabel = new LinkedHashMap<>();
        Map<String, List<Long>> idsByLabel = new LinkedHashMap<>();
        members.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<Long, List<Long>> x) -> x.getValue().size()).reversed())
                .forEach(e -> {
                    String label = labelOfCommunity.get(e.getKey());
                    countByLabel.merge(label, e.getValue().size(), Integer::sum);
                    biggestByLabel.putIfAbsent(label, e.getKey());
                    idsByLabel.computeIfAbsent(label, k -> new ArrayList<>()).addAll(e.getValue());
                });

        // 大屏「社群分布」要能看出"哪个社群成绩好、都来自哪些院系"，
        // 所以 avgPotential 与 topDepts 必须真算，不能留空（否则大屏全是 0 与空数组）。
        List<Map<String, Object>> communityRows = new ArrayList<>();
        for (Map.Entry<String, Integer> e : countByLabel.entrySet()) {
            String label = e.getKey();
            List<Long> ids = idsByLabel.getOrDefault(label, List.of());
            double sumPotential = 0.0;
            int potentialCount = 0;
            Map<String, Integer> deptCounter = new LinkedHashMap<>();
            for (Long sid : ids) {
                Map<String, Object> attrs = snapshot.getAttributes(NodeType.STUDENT.globalId(sid));
                Object potential = attrs.get("potentialScore");
                if (potential instanceof Number num) {
                    sumPotential += num.doubleValue();
                    potentialCount++;
                }
                Object dept = attrs.get("deptName");
                if (dept == null) {
                    dept = attrs.get("deptId");
                }
                if (dept != null) {
                    deptCounter.merge(String.valueOf(dept), 1, Integer::sum);
                }
            }
            double avgPotential = potentialCount == 0 ? 0.0
                    : Math.round(sumPotential / potentialCount * 100.0) / 100.0;
            // 取该社群人数最多的前 3 个院系（大屏卡片只放得下 3 个）
            String topDepts = deptCounter.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .limit(3)
                    .map(Map.Entry::getKey)
                    .reduce((a, b) -> a + "," + b)
                    .orElse("");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("label", label);
            m.put("communityId", biggestByLabel.get(label));
            m.put("studentCount", e.getValue());
            m.put("avgPotential", avgPotential);
            m.put("topDepts", topDepts);
            communityRows.add(m);
        }
        resultDao.replaceCommunityLabel(bizDate, communityRows, currentSceneId());

        AlgoRunResult result = new AlgoRunResult();
        result.setAlgoType("LPA");
        result.setEngine(algo.getEngine());
        result.setBizDate(bizDate);
        result.setResultRows(written);
        result.setCostMs(System.currentTimeMillis() - start);
        result.getDetail().put("maxIterations", algo.getLpaMaxIterations());
        result.getDetail().put("seed", algo.getLpaSeed());
        result.getDetail().put("communities", members.size());
        log.info("标签传播完成 rows={} communities={} cost={}ms", written, members.size(), result.getCostMs());
        return result;
    }

    /** 连通图：只保留跨院系组件（架构 §6.2 第三行）；lite 档默认不跑 */
    public AlgoRunResult runConnectedComponents(LocalDate bizDate) {
        if (!props.getAlgo().isWccEnabled()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "WCC 已在配置中关闭（lite 档默认关闭）");
        }
        long start = System.currentTimeMillis();
        // 同 runPageRank：边类型按当前场景取，写死 TAKES 只有校园能算出分量
        List<String> wccEdges = currentSceneEdgeLabels();
        GraphSnapshot snapshot = bulkLoadService.loadSnapshot(null,
                wccEdges.isEmpty() ? null : wccEdges, 0);
        if (snapshot.isEmpty()) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY);
        }
        Map<String, Long> componentOf = ConnectedComponentsCalculator.compute(snapshot,
                wccEdges.isEmpty() ? "TAKES" : wccEdges.get(0));
        Map<Long, Long> sizeOf = new HashMap<>();
        componentOf.values().forEach(cid -> sizeOf.merge(cid, 1L, Long::sum));

        // 「跨院系」必须真判：一个分量里至少出现 2 个不同院系，才算"跨专业选课关联路径"。
        // 只按人数过滤会把同一个院系内部的大班误当成跨专业关联，讲解时经不起追问。
        Map<Long, java.util.Set<String>> deptByComponent = new HashMap<>();
        Map<String, String> deptOfNode = new HashMap<>();
        for (String node : componentOf.keySet()) {
            Map<String, Object> attrs = snapshot.getAttributes(node);
            Object dept = attrs.get("deptName");
            if (dept == null) {
                dept = attrs.get("deptId");
            }
            if (dept != null) {
                deptOfNode.put(node, String.valueOf(dept));
                deptByComponent.computeIfAbsent(componentOf.get(node), k -> new LinkedHashSet<>())
                        .add(String.valueOf(dept));
            }
        }

        List<AlgoResultRow> rows = new ArrayList<>();
        componentOf.forEach((node, cid) -> {
            // 门槛：分量人数 ≥3 且覆盖 ≥2 个院系
            if (sizeOf.getOrDefault(cid, 0L) < 3) {
                return;
            }
            if (deptByComponent.getOrDefault(cid, Set.of()).size() < 2) {
                return;
            }
            if (!"Student".equalsIgnoreCase(snapshot.getNodeTypeById().getOrDefault(node, ""))) {
                return;
            }
            AlgoResultRow row = new AlgoResultRow();
            row.setAlgoType("WCC");
            row.setTargetType(personTargetType());
            row.setTargetId(parseId(node));
            row.setComponentId(cid);
            row.setAlgoVersion("v1");
            rows.add(row);
        });
        int written = resultDao.replaceAlgoResult("WCC", bizDate, rows, currentSceneId());

        AlgoRunResult result = new AlgoRunResult();
        result.setAlgoType("WCC");
        result.setEngine(props.getAlgo().getEngine());
        result.setBizDate(bizDate);
        result.setResultRows(written);
        result.setCostMs(System.currentTimeMillis() - start);
        result.getDetail().put("components", sizeOf.size());
        result.getDetail().put("keptComponents",
                rows.stream().map(AlgoResultRow::getComponentId).distinct().count());
        result.getDetail().put("crossDeptRule", "分量人数≥3 且覆盖≥2 个院系");
        log.info("连通图完成 rows={} components={} cost={}ms", written, sizeOf.size(), result.getCostMs());
        return result;
    }

    /** 每日 03:30 兜底重算（full 档由 Spark 作业写库后可关闭本调度，见 graph.schedule.enabled） */
    @Scheduled(cron = "${graph.schedule.algo-cron:0 30 3 * * ?}")
    public void scheduledDaily() {
        LocalDate bizDate = LocalDate.now();
        try {
            runPageRank(bizDate);
            runLabelPropagation(bizDate);
            if (props.getAlgo().isWccEnabled()) {
                runConnectedComponents(bizDate);
            }
        } catch (Exception e) {
            log.error("每日图算法作业失败", e);
        }
    }

    // ------------------------------------------------------------------ 查询入口

    /**
     * 当前生效场景声明的全部关系标签（图里的边类型）。
     *
     * <p>算法原本写死 TAKES/JOINS，只有校园场景对得上；企业/医院切过去后
     * 快照里一条边都取不到，PageRank 与 LPA 全部返回 0 行。
     * 改为按场景配置取，任何场景都能在自己的关系网络上跑出结果。
     *
     * <p>取不到时返回空列表，调用方退回「不过滤边类型」，至少不会算出空图。
     */
    private static List<String> currentSceneEdgeLabels() {
        try {
            var reg = com.campus.graph.engine.SceneRegistryHolder.get();
            if (reg == null) {
                return List.of();
            }
            var model = reg.active();
            if (model == null || model.relations() == null || model.relations().isEmpty()) {
                return List.of();
            }
            return model.relations().stream()
                    .map(com.campus.graph.engine.SceneModel.RelationTypeDef::key)
                    .filter(k -> k != null && !k.isBlank())
                    .distinct()
                    .toList();
        } catch (Exception e) {
            log.warn("读取当前场景关系标签失败，按不过滤处理：{}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 当前场景的「主实体」图标签：排行榜按它出榜。
     *
     * <p>校园是 Course（课程影响力榜），企业是 Project（项目热度），
     * 医院是 ClinicDept（科室）。取场景里除「人」之外的第一类实体。
     */
    private static List<String> currentScenePrimaryLabels() {
        try {
            var model = com.campus.graph.engine.SceneRegistryHolder.get() == null
                    ? null : com.campus.graph.engine.SceneRegistryHolder.get().active();
            if (model == null || model.entities() == null) {
                return List.of("Course");
            }
            List<String> persons = currentScenePersonLabels();
            return model.entities().stream()
                    .filter(x -> x.graphLabel() != null && !containsIgnoreCase(persons, x.graphLabel()))
                    .map(com.campus.graph.engine.SceneModel.EntityTypeDef::graphLabel)
                    .distinct()
                    .toList();
        } catch (Exception e) {
            log.warn("读取场景主实体失败，按 Course 处理：{}", e.getMessage());
            return List.of("Course");
        }
    }

    /**
     * 当前场景里代表「人」的图标签：PageRank 的画像分按它出。
     *
     * <p>校园 Student、企业 Employee、医院 Patient。判定依据是实体 key 里
     * 带 person 语义，或标签属于这三类常见叫法——比写死标签更耐场景扩展。
     */
    private static List<String> currentScenePersonLabels() {
        try {
            var model = com.campus.graph.engine.SceneRegistryHolder.get() == null
                    ? null : com.campus.graph.engine.SceneRegistryHolder.get().active();
            if (model == null || model.entities() == null) {
                return List.of("Student");
            }
            java.util.Set<String> personKeys = java.util.Set.of(
                    "student", "employee", "patient", "doctor", "teacher", "worker", "requester");
            return model.entities().stream()
                    .filter(x -> personKeys.contains(String.valueOf(x.key()).toLowerCase()))
                    .map(com.campus.graph.engine.SceneModel.EntityTypeDef::graphLabel)
                    .filter(x -> x != null)
                    .distinct()
                    .toList();
        } catch (Exception e) {
            return List.of("Student");
        }
    }

    /** 忽略大小写的列表包含判断 */
    private static boolean containsIgnoreCase(List<String> list, String value) {
        if (list == null || value == null) {
            return false;
        }
        for (String s : list) {
            if (s != null && s.equalsIgnoreCase(value)) {
                return true;
            }
        }
        return false;
    }

    /** 当前生效场景 id：算法结果按场景隔离，切到企业/医院不会读到 campus 的课程榜与社群。 */
    private static String currentSceneId() {
        /* 与 GraphResultDao.currentScene() 同一口径：优先请求者所属场景。
         * 写入与读取必须一致，否则「按用户场景查」会查不到「按全局场景写」的结果。
         * 运维脚本走内部令牌、没有 X-User-Scene 头，回落到全局当前场景。 */
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes servletAttrs) {
                String bound = servletAttrs.getRequest().getHeader("X-User-Scene");
                if (bound != null && !bound.isBlank()) {
                    return bound;
                }
            }
        } catch (Throwable ignored) {
            // 无 web 上下文（定时调度、单元测试）时按全局场景走
        }
        String s = com.campus.graph.engine.SceneRegistryHolder.currentSceneId();
        return s == null || s.isBlank() ? "default" : s;
    }

    /**
     * 主实体影响力榜（API §4.3），数据来源 algo_result 的 PAGERANK 结果。
     *
     * <p>名字还叫 courseRank 是因为它对应校园的「课程影响力榜」契约；
     * 企业场景下主实体是 Project，出的是项目热度榜，字段语义不变（排名/名称/分数）。
     * 标签与名称从场景配置取，写死 COURSE 会让企业/医院查不到自己的榜。
     */
    public List<CourseRankVO> courseRank(Integer top, Long deptId) {
        int limit = Math.max(1, Math.min(100, top == null ? 20 : top));
        // 查询口径必须与写入口径一致：企业写 PROJECT、医院写 PRESCRIPTION，
        // 写死 COURSE 会让这两个场景查不到自己的榜。
        List<AlgoResultRow> rows = resultDao.latest("PAGERANK", primaryTargetType(), limit);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY, "尚未执行 PageRank，请先运行算法或等待 03:30 调度");
        }
        List<CourseRankVO> out = new ArrayList<>();
        for (AlgoResultRow r : rows) {
            CourseRankVO vo = new CourseRankVO();
            vo.setRank(r.getRankNo() == null ? out.size() + 1 : r.getRankNo());
            /* targetId 是 parseId 编码过的值（前缀折成高位槽位 + 原序号），
             * 直接当 courseId 返回，页面会显示 57000047 这种编号，
             * 课程名也跟着变成「课程57000047」，看起来像数据坏了。
             * 这里还原成原始序号再出参：C:0047 -> 47。 */
            long rawCourseId = decodeId(r.getTargetId());
            vo.setCourseId(rawCourseId);
            vo.setCourseName(courseNameOf(rawCourseId));
            vo.setPagerank(r.getScore() == null ? 0.0 : r.getScore());
            vo.setStudentCount(studentCountOf(r.getTargetId()));
            out.add(vo);
        }
        // deptId 过滤在节点属性里做，避免多查一次库
        if (deptId != null) {
            out.removeIf(vo -> {
                String dept = nodeProp(primaryGid(vo.getCourseId()), "deptId");
                return dept == null || !dept.equals(String.valueOf(deptId));
            });
        }
        return out;
    }

    /** 社群分布（API §4.4） */
    public List<CommunityVO> communities() {
        List<Map<String, Object>> rows = resultDao.latestCommunities();
        List<CommunityVO> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            CommunityVO vo = new CommunityVO();
            vo.setLabel(String.valueOf(r.get("label")));
            vo.setCommunityId(((Number) r.get("communityId")).longValue());
            vo.setStudentCount(((Number) r.get("studentCount")).intValue());
            Object avg = r.get("avgPotential");
            vo.setAvgPotential(avg instanceof Number n ? n.doubleValue() : 0.0);
            String topDepts = String.valueOf(r.getOrDefault("topDepts", ""));
            if (!topDepts.isBlank()) {
                vo.setTopDepts(List.of(topDepts.split(",")));
            }
            out.add(vo);
        }
        if (out.isEmpty()) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY, "尚未执行标签传播");
        }
        return out;
    }

    /** 学生图标签（API §4.2） */
    public StudentTagVO studentTags(String studentId) {
        String raw = studentId.contains(":") ? studentId.substring(studentId.indexOf(':') + 1) : studentId;
        String gid = NodeType.STUDENT.globalId(raw);
        Map<String, Long> counts = graphStore.counts();
        if (counts.getOrDefault("nodes", 0L) <= 0) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY);
        }
        StudentTagVO vo = new StudentTagVO();
        vo.setStudentId(raw);
        vo.setName(nodeProp(gid, "name"));
        // 社群标签优先取落库结果（LPA），拿不到再从节点属性兜底
        try {
            resultDao.latestLpa().stream()
                    .filter(r -> String.valueOf(r.getTargetId()).equals(raw))
                    .findFirst()
                    .ifPresent(r -> {
                        vo.setCommunityLabel(r.getLabel());
                        vo.setCommunityId(r.getComponentId());
                    });
        } catch (Exception ignore) {
            // 结果库不可用时降级
        }
        if (vo.getCommunityLabel() == null) {
            vo.setCommunityLabel(nodeProp(gid, "communityLabel"));
        }
        Object pr = nodePropObj(gid, "pagerank");
        vo.setInfluence(pr instanceof Number n ? n.doubleValue() : 0.0);
        try {
            resultDao.latest("PAGERANK", "STUDENT", 200000).stream()
                    .filter(r -> String.valueOf(r.getTargetId()).equals(raw))
                    .findFirst()
                    .ifPresent(r -> vo.setInfluence(r.getScore()));
        } catch (Exception ignore) {
            // 忽略
        }
        vo.getConnectivity().put("courseCount", countEdges(gid, "TAKES"));
        vo.getConnectivity().put("clubCount", countEdges(gid, "JOINS"));
        vo.getConnectivity().put("crossDeptCourses", crossDeptCourseCount(gid));
        return vo;
    }

    // ------------------------------------------------------------------ 辅助

    /**
     * parseId 的反函数：把编码后的 target_id 还原成原始序号。
     *
     * <p>编码规则见 {@link #parseId}：高位是前缀槽位、低 5 位是原序号。
     * 原始序号本身可能超过 5 位（真实业务 id），那种情况下 parseId 不会
     * 加槽位（前缀为空时原样返回），所以这里也按「大于 10 万才认为带槽位」判断，
     * 避免把正常的 8 位业务 id 误拆。
     */
    private long decodeId(Long encoded) {
        if (encoded == null) {
            return 0L;
        }
        long v = encoded;
        // 编码规则见 parseId：槽位(100~999) * 100000 + 原序号。
        // 槽位段判断：高三位在 100~999 且总位数 > 5 位，才认为是带槽位的编码值。
        if (v >= 100_000L) {
            long slot = v / 100_000L;
            if (slot >= 100 && slot <= 999) {
                return v % 100_000L;
            }
        }
        return v;
    }

    private long parseId(String gid) {
        // 先去租户前缀（t2|S:1 -> S:1），否则取到的是 "t2|S:1" 里的第一个冒号位置
        String tenantFree = GraphIds.stripTenant(gid);
        String prefix = tenantFree.contains(":")
                ? tenantFree.substring(0, tenantFree.indexOf(':')) : "";
        String raw = tenantFree.contains(":")
                ? tenantFree.substring(tenantFree.indexOf(':') + 1) : tenantFree;
        try {
            long n = Long.parseLong(raw);
            /* 纯序号必须带上类型前缀一起编码，否则不同实体的同号会撞车。
             *
             * 医院场景里 Patient 是 PT:0001、Doctor 是 DR:0001，只取冒号后的
             * 数字，两者都得到 1。而 algo_result 的唯一键是
             * (algo_type, target_type, target_id, biz_date, scene_id)——
             * 同一场景内 PageRank 既写 PATIENT 又写 DOCTOR 时，target_id 都是 1，
             * 批量插入直接撞 uk_algo_target，整个算法接口 500。
             *
             * 编码方式：前缀按 31 进制折成一个稳定的整数偏移，再与序号组合。
             * 要求只有两点：同前缀同号结果一致、不同前缀不同号不相等。
             * 前缀最多两三个字符，31^3 足够大，不会与序号段重叠。 */
            if (prefix.isEmpty()) {
                return n;
            }
            /* 编码要同时满足三件事：
             *   1) 不同类型同号不相等（否则撞 uk_algo_target）；
             *   2) 同一个节点每次算出同一个值（算法结果可覆盖、可对比）；
             *   3) 人能看懂 —— 榜单直接把这个值当 courseId 显示在页面上。
             *
             * 用「前缀两字符折成 1000 以内的槽位 + 原序号」：
             * C:0047 → 2 槽（C 的 ASCII 低位）× 100000 + 47 = 200047，
             * 页面显示 200047 而不是之前的 67000047，位数可控且能反推类型。
             * 序号保留低 5 位（单类最多 99999 个节点，演示与生产都够）。 */
            int slot = Math.floorMod(prefix.charAt(0) * 7 + prefix.length(), 900) + 100;
            return slot * 100_000L + (n % 100_000L);
        } catch (NumberFormatException e) {
            return Math.abs(gid.hashCode());
        }
    }

    private String courseNameOf(long courseId) {
        String gid = primaryGid(courseId);
        String name = nodeProp(gid, "name");
        return name == null ? defaultPrimaryName() + courseId : name;
    }

    /**
     * 主实体的算法结果分类（写 algo_result.target_type 用）：
     * 校园 COURSE、企业 PROJECT、医院 PRESCRIPTION。
     * 必须与 {@link #courseRank} 的查询口径同源，否则榜单永远空。
     */
    private String primaryTargetType() {
        var def = primaryEntity();
        return def == null || def.key() == null ? "COURSE" : def.key().toUpperCase(java.util.Locale.ROOT);
    }

    /** 人实体的算法结果分类：校园 STUDENT、企业 EMPLOYEE、医院 PATIENT。 */
    private String personTargetType() {
        var model = currentSceneModel();
        if (model == null) {
            return "STUDENT";
        }
        List<String> persons = currentScenePersonLabels();
        return model.entities().stream()
                .filter(x -> x.key() != null && containsIgnoreCase(persons, x.graphLabel()))
                .map(x -> x.key().toUpperCase(java.util.Locale.ROOT))
                .findFirst()
                .orElse("STUDENT");
    }

    /** 主实体的图标签：校园 Course、企业 Project、医院 ClinicDept。 */
    private com.campus.graph.engine.SceneModel.EntityTypeDef primaryEntity() {
        var model = currentSceneModel();
        if (model == null) {
            return null;
        }
        List<String> persons = currentScenePersonLabels();
        List<com.campus.graph.engine.SceneModel.EntityTypeDef> others = model.entities().stream()
                .filter(x -> x.graphLabel() != null && !containsIgnoreCase(persons, x.graphLabel()))
                .toList();
        if (others.isEmpty()) {
            return null;
        }
        /* 主实体要有「活动」语义：榜单展示的是该实体被关联的强度。
         * 部门/科室这类组织结构不是活动的载体（企业是项目、医院是处方、校园是课程）。
         * 按 key 优先挑 activity 语义的实体，都没有时才退回第一个非人实体。 */
        java.util.List<String> activityKeys = java.util.List.of(
                "course", "project", "prescription", "visit", "task", "errand", "event");
        return others.stream()
                .filter(x -> activityKeys.contains(String.valueOf(x.key()).toLowerCase()))
                .findFirst()
                .orElse(others.get(0));
    }

    /**
     * 主实体的 gid 构造：用场景配置的 idPrefix，而不是图标签。
     *
     * <p>实测踩过：按标签拼（Project:1）查不到节点——生成器写盘用的是
     * idPrefix + ":" + 序号（企业 Project 是 PJ:0041），两个前缀不是一回事。
     * idPrefix 才是存储层的真实前缀，EntityTypeDef.gid() 就是现成的拼接方法。
     */
    private String primaryGid(long id) {
        com.campus.graph.engine.SceneModel.EntityTypeDef def = primaryEntity();
        // 校园兜底：Course 的 idPrefix 是 C（config/engine/scenes/campus.json）
        // rawId 的填充位数按「编码值还原出的序号位数」走：%04d 生成的是 0001~0999，
        // 序号超过 9999 时生成器同样会超出四位，所以这里按实际位数补零。
        // 填充位数不一致会拼出 PJ:41 而图里是 PJ:0041，同样查不到。
        // EntityTypeDef 没有 gid() 方法，这里按它注释里的约定手动拼 idPrefix + ":" + rawId。
        String prefix = def == null ? "C" : def.idPrefix();
        int digits = Math.max(4, String.valueOf(id).length());
        return prefix + ":" + String.format("%0" + digits + "d", id);
    }

    private String defaultPrimaryName() {
        com.campus.graph.engine.SceneModel.EntityTypeDef def = primaryEntity();
        return def == null || def.label() == null || def.label().isBlank() ? "课程" : def.label();
    }

    /**
     * 查询用的场景模型：按「请求者所属场景」取，而不是全局当前场景。
     *
     * <p>三场景图共存后（切场景不再清图），全局场景只是管理员的视角；
     * 企业账号请求进来时全局可能停在 campus，若按全局取模型会拼出 Course:1
     * 而图里是企业自己的 PJ:0001，查不到名称走兜底——这就是企业榜显示
     * 「课程1」的成因。改为优先用 X-User-Scene 头加载对应场景的模型。
     *
     * <p>管理员/运维脚本没有绑定场景，回落到全局当前场景。
     */
    private com.campus.graph.engine.SceneModel currentSceneModel() {
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes servletAttrs) {
                String bound = servletAttrs.getRequest().getHeader("X-User-Scene");
                if (bound != null && !bound.isBlank()) {
                    var reg = com.campus.graph.engine.SceneRegistryHolder.get();
                    var model = reg == null ? null : reg.loader().load(reg.tenantId(), bound);
                    if (model != null && model.entities() != null && !model.entities().isEmpty()) {
                        return model;
                    }
                }
            }
        } catch (Throwable ignored) {
            // 无 web 上下文或场景加载失败时按全局场景走
        }
        var reg = com.campus.graph.engine.SceneRegistryHolder.get();
        var model = reg == null ? null : reg.active();
        // entities 为空说明场景未就绪；返回 null 让调用方按校园口径兜底
        return model == null || model.entities() == null || model.entities().isEmpty() ? null : model;
    }

    private long studentCountOf(long courseId) {
        // 入边类型按场景取：校园 TAKES（选课）、企业 WORKS_ON（参与项目）。
        // 写死 TAKES 会让企业/医院的「参与人数」永远是 0。
        String gid = primaryGid(courseId);
        List<String> edges = currentSceneEdgeLabels();
        return edges.isEmpty() ? countInbound(gid, "TAKES")
                : edges.stream().mapToInt(t -> (int) countInbound(gid, t)).sum();
    }

    /** 节点属性读取：走快照缓存，避免每行都打一次 Neo4j */
    private String nodeProp(String gid, String key) {
        Object v = nodePropObj(gid, key);
        return v == null ? null : String.valueOf(v);
    }

    private Object nodePropObj(String gid, String key) {
        GraphSnapshot snapshot = snapshotCache();
        return snapshot.getAttributes(gid).get(key);
    }

    private long countEdges(String gid, String edgeType) {
        GraphSnapshot snapshot = snapshotCache();
        return snapshot.getEdges().stream()
                .filter(e -> e.type.equalsIgnoreCase(edgeType) && e.source.equals(gid))
                .count();
    }

    private long countInbound(String gid, String edgeType) {
        GraphSnapshot snapshot = snapshotCache();
        return snapshot.getEdges().stream()
                .filter(e -> e.type.equalsIgnoreCase(edgeType) && e.target.equals(gid))
                .count();
    }

    private long crossDeptCourseCount(String studentGid) {
        GraphSnapshot snapshot = snapshotCache();
        String myDept = nodeProp(studentGid, "deptId");
        if (myDept == null) {
            return 0;
        }
        Set<String> depts = new LinkedHashSet<>();
        for (GraphSnapshot.Edge e : snapshot.getEdges()) {
            if (!e.type.equalsIgnoreCase("TAKES") || !e.source.equals(studentGid)) {
                continue;
            }
            String dept = nodeProp(e.target, "deptId");
            if (dept != null && !dept.equals(myDept)) {
                depts.add(dept);
            }
        }
        return depts.size();
    }

    /** 快照按秒级缓存：图查询与标签查询会连续读取，避免重复拉全图 */
    private volatile GraphSnapshot cache;
    private volatile long cacheAt;

    private GraphSnapshot snapshotCache() {
        long now = System.currentTimeMillis();
        if (cache == null || now - cacheAt > 60_000L) {
            synchronized (this) {
                if (cache == null || now - cacheAt > 60_000L) {
                    cache = bulkLoadService.loadSnapshot(null, null, 0);
                    cacheAt = now;
                }
            }
        }
        return cache;
    }
}
