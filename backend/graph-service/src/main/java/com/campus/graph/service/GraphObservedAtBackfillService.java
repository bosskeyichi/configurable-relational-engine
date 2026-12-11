package com.campus.graph.service;

import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.GraphAsOfFilter;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.algorithm.GraphSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 存量节点属性补写观测时间标记（R-02 确认：迁移，而不是"按无标记即可见"长期并存）。
 *
 * <p>为什么需要：asOf 属性裁剪依赖 {@code <key>ObservedAt}。改造前灌进来的属性（批量导入、
 * 图同步、演示数据集）没有这个后缀，读侧只能按"缺标记即可见"兜底，于是新旧两套口径
 * 长期并存——同一张图里一半属性有真实观测时间、一半没有，谁也说不清历史查询可信到哪一步。
 * 补齐之后，所有属性都有观测时间，裁剪规则统一。
 *
 * <p>补的基准取 {@link GraphAsOfFilter#MIGRATED_OBSERVED_AT}（2026-01-01），不是当前时刻：
 * 补当前时刻会让 asOf 落在业务时间上的历史查询看不到改造前就存在的属性，可见性直接倒退。
 *
 * <p>只加标记、不动值：{@code <key>} 的属性值一个字节都不改，因此迁移对现有读路径透明。
 *
 * <p>幂等：已经有标记的属性跳过，重复执行不会改变任何数据。
 */
@Service
public class GraphObservedAtBackfillService {

    private static final Logger log = LoggerFactory.getLogger(GraphObservedAtBackfillService.class);

    /** 占位边类型：loadSnapshot 把空列表当作"全部边"，这里要的是"不扫边" */
    private static final String NO_EDGE = "__none__";

    private final GraphStore graphStore;
    private final GraphSceneTypes sceneTypes;

    public GraphObservedAtBackfillService(GraphStore graphStore) {
        this(graphStore, null);
    }

    @Autowired
    public GraphObservedAtBackfillService(GraphStore graphStore, GraphSceneTypes sceneTypes) {
        this.graphStore = graphStore;
        this.sceneTypes = sceneTypes;
    }

    private GraphTypeCatalog catalog() {
        return sceneTypes == null ? GraphTypeCatalog.ofEnums() : sceneTypes.catalog();
    }

    /** 用默认基准时刻迁移全部节点。 */
    public Map<String, Object> backfill() {
        return backfill(null, 0);
    }

    /**
     * 迁移全部节点的属性观测时间。
     *
     * @param observedAtText 基准观测时刻（ISO-8601 带偏移），为空时用 {@link GraphAsOfFilter#MIGRATED_OBSERVED_AT_TEXT}
     * @param maxNodes       单个节点类型最多扫描多少节点，0 表示不限
     */
    public Map<String, Object> backfill(String observedAtText, int maxNodes) {
        String text = observedAtText == null || observedAtText.isBlank()
                ? GraphAsOfFilter.MIGRATED_OBSERVED_AT_TEXT : observedAtText.trim();
        Instant at;
        try {
            at = GraphAsOfFilter.parse(text);
        } catch (IllegalArgumentException e) {
            throw new com.campus.graph.common.BizException(
                    com.campus.graph.common.ErrorCode.PARAM_INVALID, e.getMessage());
        }
        // 基准时刻写回字符串用同一份解析结果，避免同一请求里出现两个"同一时刻"的不同写法
        String marker = GraphAsOfFilter.format(at);

        int scannedNodes = 0;
        int updatedNodes = 0;
        int markedProps = 0;
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (GraphTypeRef type : catalog().types()) {
            // 边类型传一个不存在的值：本次只关心节点属性，按空列表传会把全图关系也扫一遍
            GraphSnapshot snapshot = graphStore.loadSnapshot(List.of(type.getLabel()), List.of(NO_EDGE), maxNodes);
            int typeMarked = 0;
            for (String gid : snapshot.nodeIdsOfType(type.getLabel())) {
                scannedNodes++;
                Map<String, Object> attrs = snapshot.getAttributes(gid);
                Set<String> missing = missingMarkers(attrs);
                if (missing.isEmpty()) {
                    continue;
                }
                String nodeId = businessIdOf(type, gid);
                boolean updated = false;
                for (String key : missing) {
                    // 写的是 <key>ObservedAt 这个新键，不是覆盖 <key> 本身的值：
                    // 迁移是"补元数据"，动了值就与改造前的数据不一致了
                    if (graphStore.setNodeProperty(type, nodeId,
                            key + GraphAsOfFilter.OBSERVED_AT_SUFFIX, marker)) {
                        typeMarked++;
                        updated = true;
                    }
                }
                if (updated) {
                    updatedNodes++;
                }
            }
            if (typeMarked > 0) {
                byType.put(type.getLabel(), typeMarked);
            }
            markedProps += typeMarked;
        }
        if (markedProps > 0) {
            log.info("存量属性观测时间迁移完成：扫描节点 {}，更新节点 {}，补标记 {} 条，基准 {}", 
                    scannedNodes, updatedNodes, markedProps, marker);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("observedAt", marker);
        out.put("scannedNodes", scannedNodes);
        out.put("updatedNodes", updatedNodes);
        out.put("markedProps", markedProps);
        out.put("byType", byType);
        return out;
    }

    /**
     * 找出需要补标记的属性键。
     *
     * <p>avg 聚合只补逻辑属性的标记：写侧是 {@code <key>_sum} 与 {@code <key>_n} 两个辅助属性，
     * 读侧还原时看的是 {@code <key>ObservedAt}。给辅助属性各补一个标记不解决问题——
     * 还原逻辑根本不读它们，反而在图里留下两个没人看的字段。
     */
    static Set<String> missingMarkers(Map<String, Object> attrs) {
        Set<String> missing = new LinkedHashSet<>();
        if (attrs == null || attrs.isEmpty()) {
            return missing;
        }
        Set<String> avgBases = new LinkedHashSet<>();
        attrs.keySet().forEach(key -> {
            if (key.endsWith(GraphAsOfFilter.AVG_SUM_SUFFIX)) {
                String base = key.substring(0, key.length() - GraphAsOfFilter.AVG_SUM_SUFFIX.length());
                if (!base.isEmpty() && attrs.containsKey(base + GraphAsOfFilter.AVG_COUNT_SUFFIX)) {
                    avgBases.add(base);
                }
            }
        });
        // avg 基只补逻辑属性一个标记：辅助属性各自的标记没有读者，补了只是往图里塞无用字段
        for (String base : avgBases) {
            if (!attrs.containsKey(base + GraphAsOfFilter.OBSERVED_AT_SUFFIX)) {
                missing.add(base);
            }
        }
        for (String key : attrs.keySet()) {
            if (key.startsWith("__") || key.endsWith(GraphAsOfFilter.OBSERVED_AT_SUFFIX)) {
                continue;
            }
            if (isAvgHelper(key, avgBases)) {
                continue;
            }
            if (!attrs.containsKey(key + GraphAsOfFilter.OBSERVED_AT_SUFFIX)) {
                missing.add(key);
            }
        }
        return missing;
    }

    private static boolean isAvgHelper(String key, Set<String> avgBases) {
        for (String base : avgBases) {
            if (key.equals(base + GraphAsOfFilter.AVG_SUM_SUFFIX)
                    || key.equals(base + GraphAsOfFilter.AVG_COUNT_SUFFIX)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 全局 id 还原成业务主键。
     *
     * <p>存储层按业务主键定位节点（{@code upsertNode} 的入参口径），
     * 快照里给的是 {@code S:20210001} 这种全局 id，直接传进去会查不到节点。
     */
    private static String businessIdOf(GraphTypeRef type, String globalId) {
        if (globalId == null) {
            return null;
        }
        // 先剥租户前缀：非默认租户的 id 形如 t2|S:1，直接按类型前缀匹配会全部落空
        String id = com.campus.graph.domain.GraphIds.stripTenant(globalId);
        String prefix = type.globalId("");
        if (!prefix.isEmpty() && id.startsWith(prefix)) {
            return id.substring(prefix.length());
        }
        int colon = id.indexOf(':');
        return colon < 0 ? id : id.substring(colon + 1);
    }
}
