package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.GraphAsOfFilter;
import com.campus.graph.domain.GraphIds;
import com.campus.graph.domain.GraphEdge;
import com.campus.graph.domain.GraphNode;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.GraphView;
import com.campus.graph.dto.MatchItemVO;
import com.campus.graph.dto.MatchResponseVO;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.OrderLifecycle;
import com.campus.graph.match.MatchWeights;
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
 * 供需双边匹配（docs/API契约.md §4.10，docs/第三轮asOf与双边匹配设计.md §2）。
 *
 * <p>候选集来自任务的二跳邻接：{@code 任务 -REQUIRES-> 技能 <-HAS_SKILL- 接单者} 与
 * {@code 任务 -LOCATED_AT-> 区域 <-SERVES- 接单者} 两路的并集。只按技能取会漏掉
 * "技能不符但就在隔壁"的人，只按区域取会漏掉"远但正好会这活"的人。
 *
 * <p>评分为两侧各自归一化后取<b>较小值</b>，不是加权和：加权和会让"任务方 0.95 + 接单者 0.1"
 * 合成出 0.5 的中间分，看起来像个还行的候选，实际是这个人根本不想接。
 *
 * <p>时间窗按调用时刻自己判定，而不是只靠存储的 asOf 查询：这里需要区分
 * "从没服务过这个区域"和"服务过但已关闭"——前者只是缺数据，后者要排除。
 */
@Service
public class BilateralMatchService {

    private static final Logger log = LoggerFactory.getLogger(BilateralMatchService.class);

    /**
     * 参与候选遍历的关系名。刻意不放进场景配置：遍历方向是算法结构而不是数据字典，
     * 配置化之后"改错一个字段就查不到候选"的故障很难排查（设计 §3.1）。
     */
    private static final String REL_REQUIRES = "REQUIRES";
    private static final String REL_HAS_SKILL = "HAS_SKILL";
    private static final String REL_SERVES = "SERVES";
    private static final String REL_ACCEPTS = "ACCEPTS";
    private static final String REL_LOCATED_AT = "LOCATED_AT";

    /** 实体标签。换场景要改这几处，取舍见设计 §3.1。 */
    private static final String LABEL_TASK = "Task";
    private static final String LABEL_WORKER = "Worker";
    private static final String LABEL_SKILL = "Skill";
    private static final String LABEL_AREA = "Area";

    /** 区域中心点属性名：task 已占用 lng/lat 作取件坐标，area 用 centerLng/centerLat。 */
    private static final String AREA_LNG = "centerLng";
    private static final String AREA_LAT = "centerLat";

    /** 单次匹配最多展开的候选数。防止一个热门技能把接口拖成全图遍历。 */
    private static final int MAX_CANDIDATES = 200;

    private final GraphStore graphStore;
    private final GraphSceneTypes sceneTypes;
    private final GraphProperties props;

    public BilateralMatchService(GraphStore graphStore, GraphSceneTypes sceneTypes, GraphProperties props) {
        this.graphStore = graphStore;
        this.sceneTypes = sceneTypes;
        this.props = props;
    }

    /** 契约入口：top 缺省取默认值，时间窗按调用时刻判定，只推还开放接单的任务。 */
    public MatchResponseVO match(String taskId, Integer top) {
        return match(taskId, top, null);
    }

    /**
     * 按 open 口径匹配：{@code onlyOpen=true} 时任务必须还是 {@code published}。
     *
     * <p>为什么默认 true：已接单、已完成、已取消的任务继续推人，得到的是"推了也接不了"
     * 的候选，比不推更糟。老调用点拿到的行为因此更正确，不存在期待"给我推荐已完成的单"的场景。
     *
     * @param onlyOpen 只取还开放接单的任务（status=published）；false 时不做状态过滤，供对账排查
     */
    public MatchResponseVO match(String taskId, Integer top, boolean onlyOpen) {
        return matchInternal(taskId, top, null, onlyOpen);
    }

    /**
     * 按指定时刻判定时间窗的匹配。
     *
     * @param asOf 时间窗判定与回显用的时刻，null 表示当前时刻；不影响属性取值（图只存当前值）
     * @throws BizException 40001 taskId 为空 / 当前场景无匹配所需类型；40002 任务不存在；60004 图未就绪
     */
    public MatchResponseVO match(String taskId, Integer top, Instant asOf) {
        return matchInternal(taskId, top, asOf, true);
    }

    /**
     * 带时间窗与状态口径的完整入口（内部共用）。
     *
     * <p>两个公开重载都收敛到这里：分开写两份会把"状态过滤放在取节点之前还是之后"这类
     * 顺序问题变成两处独立实现，迟早不一致。
     *
     * @throws BizException 40001 任务已不开放接单；40002 任务不存在；60004 图未就绪
     */
    public MatchResponseVO match(String taskId, Integer top, Instant asOf, boolean onlyOpen) {
        return matchInternal(taskId, top, asOf, onlyOpen);
    }

    private MatchResponseVO matchInternal(String taskId, Integer top, Instant asOf, boolean onlyOpen) {
        if (taskId == null || taskId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "taskId 不能为空");
        }
        if (graphStore.counts().getOrDefault("nodes", 0L) <= 0L) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY);
        }
        Instant at = asOf == null ? Instant.now() : asOf;
        int topN = normalizeTop(top);
        Types types = resolveTypes();

        String taskRaw = rawId(taskId);
        String taskGid = types.task.globalId(taskRaw);
        GraphView taskView = graphStore.findSubgraph(types.task, taskRaw, 2, readLimit());
        Map<String, GraphNode> taskNodes = indexNodes(taskView);
        GraphNode taskNode = taskNodes.get(taskGid);
        if (taskNode == null) {
            throw new BizException(ErrorCode.TARGET_NOT_FOUND, "任务 " + taskId + " 不存在");
        }
        // 候选池只取还开放接单的任务：已接单/已完成/已取消的单再推人，推了也接不了。
        //
        // 没有 status 属性的任务放行，不按"未发布"拒绝：那是改造前灌进来的存量数据
        // （批量导入、图同步），它从未纳入状态机管理，拦掉等于让存量任务一夜之间查不到候选。
        // 这与 asOf 里"属性无观测标记即可见"是同一个取舍——缺数据不等于被否定。
        // 事件侧仍然严格：TASK_ACCEPTED 必须来自 published，存量任务要接单得先走发布。
        if (onlyOpen) {
            String status = OrderLifecycle.normalize(
                    asText(taskNode.getProps().get(OrderLifecycle.STATUS_KEY)));
            if (!status.isEmpty() && !OrderLifecycle.PUBLISHED.equals(status)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "任务 " + taskGid + " 当前 " + status + "，不开放接单，不再推荐候选");
            }
        }

        Set<String> requiredSkills = new LinkedHashSet<>();
        Set<String> taskAreas = new LinkedHashSet<>();
        Map<String, Set<String>> reachedByWorker = new LinkedHashMap<>();
        for (GraphEdge edge : taskView.getEdges()) {
            String type = edge.getType();
            if (REL_REQUIRES.equals(type) && taskGid.equals(edge.getSource())) {
                requiredSkills.add(edge.getTarget());
            } else if (REL_LOCATED_AT.equals(type) && taskGid.equals(edge.getSource())) {
                taskAreas.add(edge.getTarget());
            } else if (REL_HAS_SKILL.equals(type)) {
                reachedByWorker.computeIfAbsent(edge.getSource(), k -> new LinkedHashSet<>()).add(edge.getTarget());
            } else if (REL_SERVES.equals(type)) {
                reachedByWorker.computeIfAbsent(edge.getSource(), k -> new LinkedHashSet<>()).add(edge.getTarget());
            }
        }

        // 候选：技能命中任一要求技能，或服务区域覆盖任务区域；两路取并集
        Set<String> candidates = new LinkedHashSet<>();
        for (Map.Entry<String, Set<String>> entry : reachedByWorker.entrySet()) {
            GraphNode node = taskNodes.get(entry.getKey());
            if (node == null || !LABEL_WORKER.equalsIgnoreCase(node.getLabel())) {
                continue;
            }
            Set<String> reached = entry.getValue();
            boolean skillHit = reached.stream().anyMatch(requiredSkills::contains);
            boolean areaHit = reached.stream().anyMatch(taskAreas::contains);
            if (skillHit || areaHit) {
                candidates.add(entry.getKey());
            }
        }
        List<String> ordered = new ArrayList<>(candidates);
        ordered.sort(BilateralMatchService::compareWorkerId);
        if (ordered.size() > MAX_CANDIDATES) {
            ordered = ordered.subList(0, MAX_CANDIDATES);
        }

        Point taskPoint = taskPoint(taskNode, taskAreas, taskNodes);
        double budget = raw(taskNode.getProps(), "budget");
        double urgency = raw(taskNode.getProps(), "urgeLevel");

        List<MatchItemVO> items = new ArrayList<>();
        for (String workerGid : ordered) {
            Fact fact = loadWorkerFact(types, workerGid, at);
            if (fact == null) {
                continue;
            }
            // 服务已关：所有 SERVES 段都过期说明当前不接单；从没有 SERVES 记录的按缺数据保留
            if (fact.servesSeen > 0 && fact.openAreas.isEmpty()) {
                continue;
            }
            // 手上有未关闭的接单段就不再推：推过去也是拒单
            if (fact.openOrders > 0) {
                continue;
            }
            fact.nearestAreaKm = nearestKm(taskPoint, fact.areas);
            items.add(score(taskPoint, taskAreas, requiredSkills, fact, budget, urgency));
        }

        items.sort(Comparator.comparingDouble(MatchItemVO::getFinalScore).reversed()
                .thenComparing(MatchItemVO::getWorkerId, BilateralMatchService::compareWorkerId));
        List<MatchItemVO> page = items.size() > topN ? new ArrayList<>(items.subList(0, topN)) : items;
        log.info("双边匹配 task={} 候选={} 返回={} scorer={}", taskGid, items.size(), page.size(), MatchWeights.SCORER);
        return new MatchResponseVO(taskGid,
                taskNode.getName() == null ? taskGid : taskNode.getName(),
                MatchWeights.SCORER, asOfText(at), page);
    }

    /** 单条候选的两侧评分与理由。理由里的数值直接取自因子，不做二次修饰。 */
    private MatchItemVO score(Point taskPoint, Set<String> taskAreas, Set<String> requiredSkills,
                              Fact fact, double budget, double urgency) {
        List<String> reasons = new ArrayList<>();

        // ---- 需求侧：任务挑人 ----
        int hit = 0;
        for (String skill : fact.skillLevels.keySet()) {
            if (requiredSkills.contains(skill)) {
                hit++;
            }
        }
        int required = requiredSkills.size();
        double coverage;
        if (required == 0) {
            coverage = 1.0;
            reasons.add("任务未声明技能要求");
        } else {
            coverage = (double) hit / required;
            reasons.add("技能匹配 " + hit + "/" + required);
        }
        double levelFactor = levelFactor(fact.skillLevels, requiredSkills);
        double reliabilityFactor = reliabilityFactor(fact.reliabilityRaw);
        double distanceFactor;
        if (taskPoint == null || fact.nearestAreaKm == null) {
            distanceFactor = MatchWeights.NEUTRAL;
            reasons.add("缺少区域坐标，距离取中性值");
        } else {
            distanceFactor = 1.0 - Math.min(fact.nearestAreaKm, MatchWeights.MAX_DISTANCE_KM) / MatchWeights.MAX_DISTANCE_KM;
            reasons.add("距任务 " + km(fact.nearestAreaKm) + "km");
        }
        double demand = MatchWeights.DEMAND_SKILL_COVERAGE * coverage
                + MatchWeights.DEMAND_SKILL_LEVEL * levelFactor
                + MatchWeights.DEMAND_DISTANCE * distanceFactor
                + MatchWeights.DEMAND_RELIABILITY * reliabilityFactor;

        // ---- 供给侧：人挑任务 ----
        double areaFactor;
        if (!fact.openAreas.isEmpty() && fact.openAreas.stream().anyMatch(taskAreas::contains)) {
            areaFactor = 1.0;
            reasons.add("服务区域重合");
        } else if (fact.nearestAreaKm != null) {
            areaFactor = 1.0 - Math.min(fact.nearestAreaKm, MatchWeights.MAX_DISTANCE_KM) / MatchWeights.MAX_DISTANCE_KM;
            reasons.add("距服务区 " + km(fact.nearestAreaKm) + "km");
        } else {
            areaFactor = MatchWeights.NEUTRAL;
            reasons.add("缺少区域坐标，可达因子取中性值");
        }
        double incomeFactor = budget < 0 ? MatchWeights.NEUTRAL : clamp01(budget / MatchWeights.INCOME_CAP);
        double urgencyFactor = urgency < 0 ? MatchWeights.NEUTRAL : clamp01(urgency / MatchWeights.URGENCY_MAX);
        double loadFactor = 1.0 - (double) Math.min(fact.openOrders, MatchWeights.MAX_ACTIVE_ORDERS)
                / MatchWeights.MAX_ACTIVE_ORDERS;
        reasons.add(fact.openOrders == 0 ? "当前无进行中订单" : "手上 " + fact.openOrders + " 单");
        double supply = MatchWeights.SUPPLY_AREA * areaFactor
                + MatchWeights.SUPPLY_INCOME * incomeFactor
                + MatchWeights.SUPPLY_URGENCY * urgencyFactor
                + MatchWeights.SUPPLY_LOAD * loadFactor;

        double demandScore = round4(clamp01(demand));
        double supplyScore = round4(clamp01(supply));
        double finalScore = round4(Math.min(demandScore, supplyScore));
        String name = fact.name == null || fact.name.isBlank() ? fact.gid : fact.name;
        return new MatchItemVO(fact.gid, name, finalScore, demandScore, supplyScore, reasons);
    }

    /** 技能等级因子：命中技能里有等级记录的取均值；一条都没记录时给中性值。 */
    private double levelFactor(Map<String, Double> skillLevels, Set<String> requiredSkills) {
        double sum = 0d;
        int counted = 0;
        for (Map.Entry<String, Double> entry : skillLevels.entrySet()) {
            if (!requiredSkills.contains(entry.getKey()) || entry.getValue() == null) {
                continue;
            }
            sum += clamp01(entry.getValue() / MatchWeights.SKILL_LEVEL_MAX);
            counted++;
        }
        return counted == 0 ? MatchWeights.NEUTRAL : sum / counted;
    }

    /** 可靠度先除以量纲再裁剪到 0-1；缺值给中性值，不按 0 算。 */
    private double reliabilityFactor(double raw) {
        return raw < 0 ? MatchWeights.NEUTRAL : clamp01(raw / MatchWeights.RELIABILITY_SCALE);
    }

    /** 读接单者一跳视图：服务区域、进行中订单、技能等级与可靠度都在这里。 */
    private Fact loadWorkerFact(Types types, String workerGid, Instant at) {
        String workerRaw = rawId(workerGid);
        if (!graphStore.nodeExists(types.worker, workerRaw)) {
            return null;
        }
        GraphView view = graphStore.findSubgraph(types.worker, workerRaw, 1, readLimit());
        Map<String, GraphNode> nodes = indexNodes(view);
        GraphNode self = nodes.get(workerGid);
        if (self == null) {
            return null;
        }
        Fact fact = new Fact(workerGid, self.getName(), raw(self.getProps(), "reliabilityScore"));
        for (GraphEdge edge : view.getEdges()) {
            if (!workerGid.equals(edge.getSource())) {
                continue;
            }
            if (REL_SERVES.equals(edge.getType())) {
                fact.servesSeen++;
                if (GraphAsOfFilter.isEdgeActive(edge.getProps(), at)) {
                    fact.openAreas.add(edge.getTarget());
                    GraphNode area = nodes.get(edge.getTarget());
                    if (area != null) {
                        fact.areas.put(edge.getTarget(), area);
                    }
                }
            } else if (REL_ACCEPTS.equals(edge.getType())) {
                if (GraphAsOfFilter.isEdgeActive(edge.getProps(), at)) {
                    fact.openOrders++;
                }
            } else if (REL_HAS_SKILL.equals(edge.getType())) {
                fact.skillLevels.put(edge.getTarget(), numeric(edge.getProps().get("level")));
            }
        }
        return fact;
    }

    /** 任务侧坐标：优先用任务自身取件坐标，缺失时退回任务所属区域中心点。 */
    private Point taskPoint(GraphNode taskNode, Set<String> taskAreas, Map<String, GraphNode> nodes) {
        Double lng = numeric(taskNode.getProps().get("lng"));
        Double lat = numeric(taskNode.getProps().get("lat"));
        if (lng != null && lat != null) {
            return new Point(lng, lat);
        }
        for (String areaGid : taskAreas) {
            Point point = areaPoint(nodes.get(areaGid));
            if (point != null) {
                return point;
            }
        }
        return null;
    }

    private Point areaPoint(GraphNode area) {
        if (area == null) {
            return null;
        }
        Double lng = numeric(area.getProps().get(AREA_LNG));
        Double lat = numeric(area.getProps().get(AREA_LAT));
        return lng == null || lat == null ? null : new Point(lng, lat);
    }

    /** 接单者最近的服务区距离；任一环节缺坐标返回 null，由调用方取中性值。 */
    private Double nearestKm(Point taskPoint, Map<String, GraphNode> areas) {
        if (taskPoint == null) {
            return null;
        }
        Double best = null;
        for (GraphNode area : areas.values()) {
            Point point = areaPoint(area);
            if (point == null) {
                continue;
            }
            double km = haversineKm(taskPoint, point);
            if (best == null || km < best) {
                best = km;
            }
        }
        return best;
    }

    /** 球面距离，单位公里。评分只要相对大小，不为几米误差引入地理库。 */
    public static double haversineKm(Point a, Point b) {
        double earthRadiusKm = 6371.0088;
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLng = Math.toRadians(b.lng() - a.lng());
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(a.lat())) * Math.cos(Math.toRadians(b.lat()))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * earthRadiusKm * Math.asin(Math.min(1d, Math.sqrt(h)));
    }

    private Types resolveTypes() {
        GraphTypeCatalog catalog = sceneTypes == null ? GraphTypeCatalog.ofEnums() : sceneTypes.catalog();
        GraphTypeRef task = catalog.byLabel(LABEL_TASK).orElse(null);
        GraphTypeRef worker = catalog.byLabel(LABEL_WORKER).orElse(null);
        GraphTypeRef skill = catalog.byLabel(LABEL_SKILL).orElse(null);
        GraphTypeRef area = catalog.byLabel(LABEL_AREA).orElse(null);
        if (task == null || worker == null || skill == null || area == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "当前场景 " + catalog.sceneId()
                    + " 不提供供需匹配：缺少 " + LABEL_TASK + "/" + LABEL_WORKER + "/" + LABEL_SKILL + "/"
                    + LABEL_AREA + " 类型，可选 " + catalog.labels());
        }
        return new Types(task, worker, skill, area);
    }

    private int readLimit() {
        return Math.max(1, props.getQuery().getMaxLimit());
    }

    private int normalizeTop(Integer top) {
        int value = top == null ? MatchWeights.DEFAULT_TOP : top;
        return Math.max(1, Math.min(MatchWeights.MAX_TOP, value));
    }

    private static Map<String, GraphNode> indexNodes(GraphView view) {
        Map<String, GraphNode> out = new LinkedHashMap<>();
        for (GraphNode node : view.getNodes()) {
            out.put(node.getId(), node);
        }
        return out;
    }

    /** 裸 id：接受 WK:1001 与 1001 两种写法，统一交给类型目录补前缀。 */
    static String rawId(String id) {
        if (id == null) {
            return null;
        }
        String tenantFree = GraphIds.stripTenant(id);
        int idx = tenantFree.indexOf(':');
        return (idx < 0 ? tenantFree : tenantFree.substring(idx + 1)).trim();
    }

    /** 数值属性：缺省或非法返回 -1，调用方据此取中性值而不是当 0 算。 */
    static double raw(Map<String, Object> props, String key) {
        Double value = props == null ? null : numeric(props.get(key));
        return value == null ? -1d : value;
    }

    static Double numeric(Object value) {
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

    /** 属性转字符串：缺值返回 null 而不是 "null"。{@code String.valueOf(null)} 会把缺值变成字面量 "null"。 */
    private static String asText(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static double clamp01(double v) {
        return Math.max(0d, Math.min(1d, v));
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    /**
     * 时间窗回显格式：与契约 §4.10 示例一致（空格分隔的本地时间）。
     *
     * <p>固定按东八区格式化而不是取系统默认时区：同一份图在不同时区的机器上部署时，
     * 回显的时刻必须能对上业务时间，不能跟着运行环境漂。
     */
    static String asOfText(Instant instant) {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(java.time.ZoneOffset.ofHours(8))
                .format(instant);
    }

    private static String km(double value) {
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }

    /**
     * workerId 升序：纯数字按数值比，其余按字典序。
     *
     * <p>不加这个次级排序，Neo4j 与内存两种存储的哈希顺序不同就会给出不同的同分列表，
     * "同一份数据重复调用结果稳定"这条验收过不了。
     */
    static int compareWorkerId(String a, String b) {
        String ra = rawId(a);
        String rb = rawId(b);
        try {
            return Long.compare(Long.parseLong(ra), Long.parseLong(rb));
        } catch (NumberFormatException e) {
            return String.valueOf(ra).compareTo(String.valueOf(rb));
        }
    }

    /** 类型目录里解析出的四类实体。 */
    private record Types(GraphTypeRef task, GraphTypeRef worker, GraphTypeRef skill, GraphTypeRef area) {
    }

    /** 平面坐标点。 */
    public record Point(double lng, double lat) {
    }

    /** 接单者一侧的事实：一次读全，避免每个因子各查一遍库。 */
    private static final class Fact {
        private final String gid;
        private final String name;
        private final double reliabilityRaw;
        private final Map<String, Double> skillLevels = new LinkedHashMap<>();
        private final Set<String> openAreas = new LinkedHashSet<>();
        private final Map<String, GraphNode> areas = new LinkedHashMap<>();
        private int servesSeen;
        private int openOrders;
        private Double nearestAreaKm;

        private Fact(String gid, String name, double reliabilityRaw) {
            this.gid = gid;
            this.name = name;
            this.reliabilityRaw = reliabilityRaw;
        }
    }
}
