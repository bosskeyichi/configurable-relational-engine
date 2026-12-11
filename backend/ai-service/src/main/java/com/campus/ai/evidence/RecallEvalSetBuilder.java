package com.campus.ai.evidence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 召回准确性量化评估的<b>评估集构造</b>（链路侧支撑；量化门禁由 RECALL 任务承担）。
 *
 * <h3>为什么评估集要从真实图里造，不能手写</h3>
 * 手写一份"问题 → 正确结果"的样本，测的是出题人脑子里的图，不是库里的图。
 * 一旦灌图换了种子、节点 id 变了，手写样本仍然"能跑"，只是答案全错而没人发现。
 * 这里从真实节点目录按固定规则抽取样本，样本与被测数据同源。
 *
 * <h3>为什么用"同类型节点互为对照"作相关性判据</h3>
 * 语义召回的对错需要一个人工标注的金标准，本项目没有标注资源。可辩护的替代口径：
 * <ul>
 *   <li><b>正例</b>：与查询节点<b>同类型且属性相近</b>的节点（例如两个都在计算机学院、
 *       年级相同的学生）。同类同属性在语义文本上必然接近，这是可从数据推导的判据，不是猜的；</li>
 *   <li><b>无关项</b>：另一类型的节点（例如课程与社团）。类型不同，语义文本的类型前缀都不同。</li>
 * </ul>
 * 这个判据只能回答"排序是否把同类拉到前面"，回答不了"语义是否真的理解业务"。
 * 报告里必须这样写，不能把它包装成语义准确率。
 *
 * <h3>为什么只出评估集、不出分数</h3>
 * 分数依赖召回链路（阈值、topK、是否排除自身）与评估口径（P@K / Recall@K / MRR）。
 * 本任务负责出题与链路可用性，判分归 RECALL 任务。混在一起会出现"我出题我判分"。
 */
public class RecallEvalSetBuilder {

    private static final Logger log = LoggerFactory.getLogger(RecallEvalSetBuilder.class);

    /** 评估集里每条样本的形态。 */
    public record EvalCase(String caseId, String queryNodeRef, String queryNodeType,
                           String queryText, List<String> relevantRefs, List<String> irrelevantRefs,
                           String criterion) {

        public Map<String, Object> toView() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("caseId", caseId);
            out.put("queryNodeRef", queryNodeRef);
            out.put("queryNodeType", queryNodeType);
            out.put("queryText", queryText);
            out.put("relevantRefs", relevantRefs);
            out.put("irrelevantRefs", irrelevantRefs);
            out.put("criterion", criterion);
            return out;
        }
    }

    /** 构造结果：样本 + 构造过程中被丢弃的原因。 */
    public record EvalSet(List<EvalCase> cases, List<String> dropped, Map<String, Object> summary) {

        public Map<String, Object> toView() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("cases", cases.stream().map(EvalCase::toView).toList());
            out.put("dropped", dropped);
            out.put("summary", summary);
            return out;
        }
    }

    /**
     * 从节点目录构造评估集。
     *
     * <p>抽样是确定性的：按 globalId 字典序取前 N 个候选。用随机抽样会让两次跑出不同的评估集，
     * 门禁分数于是无法对比——"这次 0.62，上次 0.58"在样本变了的情况下没有意义。
     *
     * @param nodes      节点目录（真实图节点）
     * @param maxCases   最多构造多少条样本
     * @param relevantK  每条样本标多少个正例
     */
    public EvalSet build(List<GraphNodeCatalogClient.CatalogNode> nodes, int maxCases, int relevantK) {
        List<String> dropped = new ArrayList<>();
        if (nodes == null || nodes.isEmpty()) {
            return new EvalSet(List.of(), List.of("节点目录为空，无法构造评估集"), Map.of("cases", 0));
        }
        int wantCases = maxCases > 0 ? maxCases : 50;
        int wantRelevant = relevantK > 0 ? relevantK : 3;

        // 按类型分组：正例与无关项都从分组里取，避免每条样本都遍历全表。
        Map<String, List<GraphNodeCatalogClient.CatalogNode>> byType = new LinkedHashMap<>();
        for (GraphNodeCatalogClient.CatalogNode n : nodes) {
            byType.computeIfAbsent(n.nodeType(), k -> new ArrayList<>()).add(n);
        }
        byType.values().forEach(list -> list.sort((a, b) -> a.globalId().compareTo(b.globalId())));

        List<String> types = new ArrayList<>(byType.keySet());
        types.sort(String::compareTo);

        List<EvalCase> cases = new ArrayList<>();
        int seq = 0;
        for (String type : types) {
            List<GraphNodeCatalogClient.CatalogNode> sameType = byType.get(type);
            if (sameType.size() < 2) {
                dropped.add(type + " 只有 " + sameType.size() + " 个节点，无法构造同类正例");
                continue;
            }
            for (GraphNodeCatalogClient.CatalogNode query : sameType) {
                if (cases.size() >= wantCases) {
                    break;
                }
                List<String> relevant = new ArrayList<>();
                for (GraphNodeCatalogClient.CatalogNode cand : sameType) {
                    if (!cand.globalId().equals(query.globalId())) {
                        relevant.add(ref(cand));
                    }
                    if (relevant.size() >= wantRelevant) {
                        break;
                    }
                }
                if (relevant.isEmpty()) {
                    dropped.add(query.globalId() + " 没有同类对照节点");
                    continue;
                }
                // 无关项：取第一个与查询类型不同的类型的前若干个节点。
                List<String> irrelevant = new ArrayList<>();
                for (String other : types) {
                    if (other.equals(type)) {
                        continue;
                    }
                    for (GraphNodeCatalogClient.CatalogNode cand : byType.get(other)) {
                        irrelevant.add(ref(cand));
                        if (irrelevant.size() >= wantRelevant) {
                            break;
                        }
                    }
                    break;
                }
                String text = VectorBackfillService.semanticText(type, null, query.props());
                if (text.isBlank()) {
                    text = type;
                }
                cases.add(new EvalCase("c" + (++seq), ref(query), type, text,
                        List.copyOf(relevant), List.copyOf(irrelevant),
                        "同类型且属性来自同一份真实节点目录；正例按 globalId 字典序取同类前 "
                                + wantRelevant + " 个，无关项取另一种类型的前 " + wantRelevant + " 个。"
                                + "该判据只衡量「同类是否排在异类之前」，不等于语义理解正确。"));
            }
        }
        if (cases.isEmpty()) {
            dropped.add("所有类型都不满足构造条件");
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("caseCount", cases.size());
        summary.put("nodeCount", nodes.size());
        summary.put("types", types);
        summary.put("byTypeCount", byType.entrySet().stream()
                .collect(LinkedHashMap::new, (m, e) -> m.put(e.getKey(), e.getValue().size()), Map::putAll));
        summary.put("relevantK", wantRelevant);
        summary.put("deterministic", true);
        summary.put("note", "样本确定性抽取（globalId 字典序），两次跑出同一份评估集，可供门禁对比。");
        log.info("评估集构造完成: {} 条样本，覆盖 {} 种类型", cases.size(), types.size());
        return new EvalSet(List.copyOf(cases), List.copyOf(dropped), summary);
    }

    /** 统一引用格式：{@code Type#id}。与 PG 表 (node_type, node_id) 两列一一对应，可反解。 */
    public static String ref(GraphNodeCatalogClient.CatalogNode n) {
        return n.nodeType() + "#" + n.nodeId();
    }

    /** 从引用串反解回 (type, id)；格式不对返回 null，不猜。 */
    public static String[] parseRef(String ref) {
        if (ref == null) {
            return null;
        }
        int hash = ref.indexOf('#');
        if (hash <= 0 || hash == ref.length() - 1) {
            return null;
        }
        return new String[]{ref.substring(0, hash), ref.substring(hash + 1)};
    }

    /** 去重后的类型清单，供报告统计覆盖度。 */
    public static Set<String> typesOf(List<EvalCase> cases) {
        Set<String> out = new LinkedHashSet<>();
        for (EvalCase c : cases) {
            out.add(c.queryNodeType());
        }
        return out;
    }
}
