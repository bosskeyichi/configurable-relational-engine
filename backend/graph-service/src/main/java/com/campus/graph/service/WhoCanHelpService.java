package com.campus.graph.service;

import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.SceneModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 问题驱动找人：「谁能帮我」。
 *
 * <h3>它解决什么</h3>
 * 组织里「这事该找谁」长期靠问同事。新人、跨部门的人最受影响。
 * 输入一句「我要给课程做关系推荐，谁能帮我」，返回几个人 + <b>可核对的理由</b>：
 * 同项目成员、同课程、同科室、在某个社群共现过。
 *
 * <h3>为什么理由必须来自数据，不能让模型生成</h3>
 * 让 LLM 写「他擅长 X」会编造。这里的每条理由都是图上真实存在的一条关系，
 * 点开能看到原始节点与关系类型。排序规则也是固定的（命中字段数 + 关系数），
 * 同一个问题两次问结果一致。
 *
 * <h3>为什么先在内存里过滤而不是写 Cypher</h3>
 * 三个场景的人实体分别是 62 / 100 / 60 个，一次快照就能全拿。为这个量级
 * 写一条带 CONTAINS 的 Cypher 并把结果拼成 DTO，比在内存里做多一层存储依赖，
 * 而且 lite 档（内存实现）也能跑同一条路径。
 */
@Service
public class WhoCanHelpService {

    private static final Logger log = LoggerFactory.getLogger(WhoCanHelpService.class);

    /** 参与匹配的属性键：不同场景的人实体各有侧重，取并集再逐项判断。 */
    private static final List<String> MATCH_ATTRS = List.of(
            "name", "jobTitle", "specialty", "title", "deptName", "department",
            "majorName", "className", "teamName", "interestTags");

    private final GraphStore graphStore;
    private final GraphSceneTypes sceneTypes;

    public WhoCanHelpService(GraphStore graphStore, GraphSceneTypes sceneTypes) {
        this.graphStore = graphStore;
        this.sceneTypes = sceneTypes;
    }

    /**
     * 按一句话找人。
     *
     * @param question 自然语言问题（不去停用词，直接做关键词包含匹配）
     * @param limit    返回人数上限
     */
    public Map<String, Object> whoCanHelp(String question, int limit) {
        if (question == null || question.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请描述你要做什么");
        }
        int top = Math.max(1, Math.min(20, limit));
        // 关键词：整句 + 拆出的片段。整句命中优先级最高
        String q = question.trim().toLowerCase(Locale.ROOT);
        List<String> tokens = tokenize(q);

        GraphSnapshot snapshot = loadSnapshot();
        Set<String> personLabels = personLabels();

        /* 两段检索，顺序有讲究：
         *
         * 1) 先按「人自身属性」匹配（姓名、岗位、专长）。这是最直接的理由。
         * 2) 再按「关系」扩展：关键词命中的是某个实体（课程 / 项目 / 科室），
         *    与该实体相连的人就是候选人。
         *
         * 第 2 步是主路径。只做第 1 步会永远查不到东西——演示数据里人的名字是
         * 「学生1」「员工1」，问「课程」时没有任何人的属性包含这两个字，
         * 但图里确实有「课程15」这样的节点，学它的人就是能帮忙的人。
         * 这也是「按工作痕迹找专家」的通用做法（Glean Expert Search 同一思路）：
         * 从内容反查人，而不是给人打标签再搜标签。 */
        Map<String, List<String>> reasonsById = new LinkedHashMap<>();
        Map<String, Integer> scoreById = new LinkedHashMap<>();

        // ---- 第 1 步：人自身属性命中 ----
        for (String id : snapshot.getNodeIds()) {
            String label = snapshot.getNodeTypeById().get(id);
            if (label == null || !personLabels.contains(label)) {
                continue;
            }
            Map<String, Object> attrs = snapshot.getAttributes(id);
            if (attrs == null || attrs.isEmpty()) {
                continue;
            }
            for (String key : MATCH_ATTRS) {
                Object v = attrs.get(key);
                if (v == null) {
                    continue;
                }
                String s = String.valueOf(v).toLowerCase(Locale.ROOT);
                for (String t : tokens) {
                    if (!t.isEmpty() && s.contains(t)) {
                        reasonsById.computeIfAbsent(id, k -> new ArrayList<>())
                                .add(attrLabel(key) + "含「" + t + "」");
                        scoreById.merge(id, s.equals(t) ? 3 : 2, Integer::sum);
                        break;
                    }
                }
            }
        }

        // ---- 第 2 步：内容节点命中 → 沿关系找人 ----
        Set<String> hitNodes = new LinkedHashSet<>();
        Map<String, String> hitName = new LinkedHashMap<>();
        for (String id : snapshot.getNodeIds()) {
            if (personLabels.contains(snapshot.getNodeTypeById().get(id))) {
                continue;
            }
            Map<String, Object> attrs = snapshot.getAttributes(id);
            String name = attrs == null ? null : String.valueOf(attrs.getOrDefault("name", ""));
            if (name == null || name.isBlank()) {
                continue;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            for (String t : tokens) {
                if (!t.isEmpty() && lower.contains(t)) {
                    hitNodes.add(id);
                    hitName.put(id, name);
                    break;
                }
            }
        }
        if (!hitNodes.isEmpty()) {
            for (GraphSnapshot.Edge e : snapshot.getEdges()) {
                String person = null;
                String content = null;
                if (hitNodes.contains(e.source)
                        && personLabels.contains(snapshot.getNodeTypeById().get(e.target))) {
                    person = e.target;
                    content = e.source;
                } else if (hitNodes.contains(e.target)
                        && personLabels.contains(snapshot.getNodeTypeById().get(e.source))) {
                    person = e.source;
                    content = e.target;
                }
                if (person == null) {
                    continue;
                }
                reasonsById.computeIfAbsent(person, k -> new ArrayList<>())
                        .add(relationLabel(e.type) + "「" + hitName.get(content) + "」");
                scoreById.merge(person, 4, Integer::sum);
            }
        }

        List<Map<String, Object>> candidates = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : scoreById.entrySet()) {
            String id = entry.getKey();
            String label = snapshot.getNodeTypeById().getOrDefault(id, "");
            Map<String, Object> attrs = snapshot.getAttributes(id);
            List<String> matched = reasonsById.getOrDefault(id, List.of());
            candidates.add(row(id, label, attrs, matched, entry.getValue(), snapshot));
        }

        // 关系数作为次级排序：同样命中时，关系更密的人更容易帮上忙
        candidates.sort(Comparator
                .comparingInt((Map<String, Object> r) -> -(int) r.get("score"))
                .thenComparingInt(r -> -(int) r.get("relationCount")));

        List<Map<String, Object>> items = candidates.subList(0, Math.min(top, candidates.size()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("question", question);
        out.put("sceneId", currentScene());
        out.put("total", candidates.size());
        out.put("items", items);
        if (items.isEmpty()) {
            out.put("hint", "没有找到匹配的人。换个说法试试，比如直接说部门名、项目名或技能名。");
        }
        return out;
    }

    /** 组装一个人的结果：基本属性 + 匹配理由 + 关系证据。 */
    private Map<String, Object> row(String id, String label, Map<String, Object> attrs,
                                    List<String> matched, int score, GraphSnapshot snapshot) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("globalId", id);
        m.put("label", label);
        m.put("name", attrs.getOrDefault("name", id));
        m.put("score", score);
        // 展示用的补充信息：有什么给什么，没有就不放，不填「-」占位
        for (String k : List.of("jobTitle", "specialty", "title", "deptName", "department",
                "majorName", "className", "teamName")) {
            Object v = attrs.get(k);
            if (v != null && !String.valueOf(v).isBlank()) {
                m.put(k, v);
            }
        }
        m.put("reasons", matched);

        /* 关系证据：这个人连了哪些类型的关系。点开能追溯到具体节点，
         * 这是「凭什么推荐他」的实体部分，不是形容词。 */
        List<Map<String, Object>> evidence = new ArrayList<>();
        int relationCount = 0;
        // Edge 的字段是 public final（source/target/type），没有 getter——
        // GraphSnapshot 是算法内部结构，刻意不写成 bean
        for (GraphSnapshot.Edge e : snapshot.getEdges()) {
            if (!id.equals(e.source) && !id.equals(e.target)) {
                continue;
            }
            relationCount++;
            if (evidence.size() < 5) {
                String other = id.equals(e.source) ? e.target : e.source;
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("relation", e.type);
                ev.put("relationLabel", relationLabel(e.type));
                ev.put("targetType", snapshot.getNodeTypeById().getOrDefault(other, ""));
                Map<String, Object> oa = snapshot.getAttributes(other);
                ev.put("targetName", oa == null ? other : oa.getOrDefault("name", other));
                evidence.add(ev);
            }
        }
        m.put("relationCount", relationCount);
        m.put("evidence", evidence);
        return m;
    }

    /**
     * 加载当前场景的图快照。
     *
     * <p>必须传明确的标签列表，不能传 {@code null}：Neo4jGraphStore 收到空列表时
     * 会用 {@code catalog().labels()}——那是**全局激活场景**的标签。分实例后员工
     * 实例里没有 Student 标签，快照为空，找人恒返回 0 条且不报错。
     *
     * <p>这与「库按请求场景路由、判据按全局场景」是同一类错误的另一处表现：
     * 连对了库，却按另一套标签去筛。
     */
    private GraphSnapshot loadSnapshot() {
        String shard = com.campus.graph.config.SceneDbContext.shard();
        List<String> labels = null;
        List<String> edges = null;
        if (sceneTypes != null) {
            try {
                var cat = sceneTypes.catalogForScene(shard);
                labels = cat.labels();
                /* 边类型也必须传：传 null 时 Neo4jGraphStore 用全局场景的
                 * relationKeys()，企业实例的 WORKS_ON / MEMBER_OF 不在其中，
                 * 快照里一条边都没有。表现是「人找到了但理由是空的」，
                 * 甚至因为匹配只靠关系而整体返回 0 条。 */
                edges = cat.relationKeys();
            } catch (Exception ignored) {
                // 目录不可用时按 null 走全局，至少不抛异常
            }
        }
        try {
            return graphStore.loadSnapshot(
                    labels == null || labels.isEmpty() ? null : labels,
                    edges == null || edges.isEmpty() ? null : edges, 5000);
        } catch (Exception e) {
            log.warn("找人时加载图快照失败：{}", e.getMessage());
            return new GraphSnapshot();
        }
    }

    /**
     * 当前场景的「人」实体标签。
     *
     * <p>走 {@code sceneTypes.catalogForScene(shard)} 而不是直接读 SceneRegistry：
     * 这条路径已被 node-catalog 验证过（带场景头能拿到对应域的标签），
     * 而 {@code reg.loader().load(...)} 在部分场景下会失败并回落到全局，
     * 表现是「库连对了、人实体标签却是别的场景的」，匹配恒为空且不报错。
     *
     * <p>人实体的判定用标签前缀：Student / Employee / Doctor / Patient 各场景
     * 一一对应，且 graphLabel 是稳定标识（配置里改 key 不影响这里）。
     */
    private Set<String> personLabels() {
        Set<String> out = new LinkedHashSet<>();
        String shard = com.campus.graph.config.SceneDbContext.shard();
        try {
            if (sceneTypes != null) {
                for (String label : sceneTypes.catalogForScene(shard).labels()) {
                    String l = label == null ? "" : label.toLowerCase(Locale.ROOT);
                    if (l.contains("student") || l.contains("employee")
                            || l.contains("doctor") || l.contains("patient") || l.contains("worker")) {
                        out.add(label);
                    }
                }
            }
        } catch (Exception ignored) {
            // 目录不可用时下面按全局场景再试一次
        }
        if (out.isEmpty()) {
            var reg = com.campus.graph.engine.SceneRegistryHolder.get();
            if (reg != null) {
                try {
                    reg.active().entities().stream()
                            .filter(e -> e.key() != null && (e.key().contains("student") || e.key().contains("employee")
                                    || e.key().contains("doctor") || e.key().contains("patient")))
                            .forEach(e -> out.add(e.graphLabel()));
                } catch (Exception ignored) {
                    // 保持空集合，调用方会返回"没找到"
                }
            }
        }
        return out;
    }

    /**
     * 当前请求所属场景的模型。
     *
     * <p>必须与图路由同源（{@link com.campus.graph.config.SceneDbContext#shard()}），
     * 不能用 {@code reg.active()}——那是全局激活场景。用错的话：员工账号的请求
     * 连的是企业实例（快照里有 Employee），但人实体标签取的是校园的 Student，
     * 匹配结果恒为空。这种「库对了、判据错了」的错不报异常，只返回 0 条。
     */
    private SceneModel currentModel() {
        var reg = com.campus.graph.engine.SceneRegistryHolder.get();
        if (reg == null) {
            return null;
        }
        String shard = com.campus.graph.config.SceneDbContext.shard();
        try {
            SceneModel own = reg.loader().load(reg.tenantId(), shard);
            if (own != null && own.entities() != null && !own.entities().isEmpty()) {
                return own;
            }
        } catch (Exception ignored) {
            // 配置不可用时回落到全局，至少页面能开
        }
        return reg.active();
    }

    private String currentScene() {
        return com.campus.graph.config.SceneDbContext.shard();
    }

    private static List<String> tokenize(String q) {
        // 去掉常见疑问词，剩下的按非汉字/非字母数字切
        String cleaned = q.replaceAll("我要|我想|帮我|谁能|谁可以|找谁|请问|一下|怎么|如何|能帮|这活|这事", " ");
        List<String> out = new ArrayList<>();
        out.add(q);
        for (String t : cleaned.split("[\\s，,。.、；;:：!！?？]+")) {
            if (!t.isBlank() && t.length() >= 2 && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    private static String attrLabel(String key) {
        return switch (key) {
            case "jobTitle" -> "岗位";
            case "specialty" -> "专长";
            case "title" -> "职称";
            case "deptName", "department" -> "部门";
            case "majorName" -> "专业";
            case "className" -> "班级";
            case "teamName" -> "团队";
            case "interestTags" -> "兴趣";
            default -> "姓名";
        };
    }

    private static String relationLabel(String relation) {
        return switch (relation) {
            case "MEMBER_OF" -> "所属";
            case "TAKES" -> "选课";
            case "WORKS_ON" -> "参与项目";
            case "COLLABORATES" -> "协作";
            case "TREATED_BY", "PATIENT_OF" -> "就诊";
            case "REFERS_TO" -> "转诊";
            case "COLLAB_DOCTOR" -> "会诊";
            case "REPORTS_TO" -> "汇报";
            case "IN_DEPT", "UNDER_DEPT" -> "归属";
            default -> relation;
        };
    }
}
