package com.campus.graph.controller;

import com.campus.graph.common.R;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.algorithm.GraphSnapshot;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按实体属性的通用排行。
 *
 * <h3>为什么需要它</h3>
 * PageRank 榜单只回答「谁在结构上更居中」，它给的是全图节点按分数的排序，
 * 主实体按场景配置挑（校园课程 / 企业项目 / 医院就诊）。
 * 但医院的「医生诊疗排行」问的不是中心性，而是「谁接的病例多」——
 * 这个数在医生节点的 {@code caseCount} 属性上，不在算法结果里。
 *
 * <p>用 PageRank 顶替会让榜单显示「就诊1/就诊2」（主实体是 visit），
 * 标题却写「医生诊疗排行」，看的人找不到一个医生名字。
 *
 * <h3>边界</h3>
 * 只读、只返回快照里存在的实体；没有该属性的节点跳过而不是记 0——
 * 「没这个字段」和「这个字段是 0」在榜单上不该长得一样。
 */
@RestController
@RequestMapping("/api/graph/rank")
public class EntityRankController {

    private final GraphStore graphStore;

    public EntityRankController(GraphStore graphStore) {
        this.graphStore = graphStore;
    }

    /**
     * @param label  实体标签，如 Doctor / Project / Course
     * @param metric 排序属性，如 caseCount / headcount
     * @param top    返回条数，默认 10，上限 50
     */
    @GetMapping("/entity")
    public R<List<Map<String, Object>>> rankByMetric(
            @RequestParam String label,
            @RequestParam String metric,
            @RequestParam(required = false) Integer top) {

        int limit = Math.max(1, Math.min(50, top == null ? 10 : top));
        GraphSnapshot snapshot = graphStore.loadSnapshot(List.of(label), null, 5000);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String gid : snapshot.nodeIdsOfType(label)) {
            Map<String, Object> attrs = snapshot.getAttributes(gid);
            Object raw = attrs == null ? null : attrs.get(metric);
            if (raw == null) {
                continue;
            }
            double value;
            try {
                value = Double.parseDouble(String.valueOf(raw));
            } catch (NumberFormatException e) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", gid);
            row.put("name", attrs.getOrDefault("name", gid));
            row.put("value", Math.round(value * 100.0) / 100.0);
            rows.add(row);
        }
        rows.sort(Comparator.comparingDouble((Map<String, Object> r) -> (Double) r.get("value")).reversed());
        return R.ok(rows.subList(0, Math.min(limit, rows.size())));
    }
}
