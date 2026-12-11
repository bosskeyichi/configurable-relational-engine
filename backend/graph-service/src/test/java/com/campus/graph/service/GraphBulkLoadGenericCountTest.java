package com.campus.graph.service;

import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.SceneTypeRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 通用导入的计数口径回归。
 *
 * <p>守的是一条具体缺陷：importGeneric 原先按 upsertNode 的返回值（是否新建）计数，
 * 而节点已存在时它返回 false —— 重新灌同一场景就报「0 个节点、137 条边」，
 * 前端据此判断「图里没有组织数据」，整页显示空态。
 * 判据是「写入成功」，不是「新建」。
 */
class GraphBulkLoadGenericCountTest {

    private static GraphDataset datasetWithOneNode(String label, String prefix, String bizId) {
        GraphDataset ds = new GraphDataset();
        Map<String, List<GraphDataset.NodeRow>> nodes = new LinkedHashMap<>();
        GraphDataset.NodeRow row = new GraphDataset.NodeRow();
        row.setId(bizId);
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("name", "员工1");
        row.setProps(props);
        nodes.put(label, List.of(row));
        ds.setGenericNodes(nodes);
        Map<String, String> prefixes = new LinkedHashMap<>();
        prefixes.put(label, prefix);
        ds.setGenericIdPrefixes(prefixes);
        ds.setGenericEdges(List.of());
        return ds;
    }

    @Test
    @DisplayName("同一份数据集灌两次，第二次节点数不能变成 0")
    void reimportSameDatasetKeepsNodeCount() {
        InMemoryGraphStore store = new InMemoryGraphStore();
        GraphBulkLoadService service = new GraphBulkLoadService(store, null, new com.campus.graph.config.GraphProperties());

        Map<String, Object> first = service.importDataset(datasetWithOneNode("Employee", "E", "0001"));
        assertEquals(1, first.get("Employee"), "首次导入应报 1 个节点，实际：" + first);

        Map<String, Object> second = service.importDataset(datasetWithOneNode("Employee", "E", "0001"));
        assertEquals(1, second.get("Employee"),
                "重复导入同一节点时计数必须是「写入成功」而不是「新建」，否则前端会判空。实际：" + second);
    }

    @Test
    @DisplayName("store 字段报存储实现自身类型，不报配置里的 neo4j uri")
    void storeFieldReportsActualStoreType() {
        InMemoryGraphStore store = new InMemoryGraphStore();
        GraphBulkLoadService service = new GraphBulkLoadService(store, null, new com.campus.graph.config.GraphProperties());
        Map<String, Object> stat = service.importDataset(datasetWithOneNode("Employee", "E", "0001"));
        Object storeType = stat.get("store");
        assertTrue(storeType != null && !String.valueOf(storeType).startsWith("bolt://"),
                "内存图档的 store 不应报 bolt:// 地址，实际：" + storeType);
    }
}
