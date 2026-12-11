package com.campus.graph;

import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.common.BizException;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphView;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RelationType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内存图存储的行为测试：它同时是 Neo4j 实现的"语义参照"，
 * 两条实现必须表现一致（单写者原则下的可替换性）。
 */
class InMemoryGraphStoreTest {

    private InMemoryGraphStore store;

    @BeforeEach
    void setUp() {
        store = new InMemoryGraphStore();
        store.upsertNode(NodeType.STUDENT, "20210001", node("张三", "1"));
        store.upsertNode(NodeType.STUDENT, "20210002", node("李四", "1"));
        store.upsertNode(NodeType.STUDENT, "20210003", node("王五", "2"));
        store.upsertNode(NodeType.COURSE, "1001", node("高等数学", "1"));
        store.upsertNode(NodeType.COURSE, "1002", node("机器学习", "1"));
        store.upsertNode(NodeType.CLUB, "301", node("算法社", null));
    }

    private Map<String, Object> node(String name, String deptId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        if (deptId != null) {
            m.put("deptId", deptId);
        }
        return m;
    }

    @Test
    @DisplayName("节点写入后可按全局 id 查询到，重复写入不产生重复节点")
    void upsertNodeIsIdempotent() {
        int before = store.counts().get("nodes").intValue();
        store.upsertNode(NodeType.STUDENT, "20210001", node("张三", "1"));
        assertEquals(before, store.counts().get("nodes").intValue());
    }

    @Test
    @DisplayName("边写入：两端节点都存在才成功，否则返回 false（不产生孤儿边）")
    void edgeRequiresBothEndpoints() {
        assertTrue(store.upsertEdge(NodeType.STUDENT, "20210001", RelationType.TAKES, "1001", null));
        assertFalse(store.upsertEdge(NodeType.STUDENT, "20210001", RelationType.TAKES, "9999", null));
    }

    @Test
    @DisplayName("子图查询：depth=1 只返回一跳邻居，depth=2 返回两跳")
    void subgraphRespectsDepth() {
        store.upsertEdge(NodeType.STUDENT, "20210001", RelationType.TAKES, "1001", null);
        store.upsertEdge(NodeType.STUDENT, "20210002", RelationType.TAKES, "1001", null);
        store.upsertEdge(NodeType.COURSE, "1001", RelationType.PREREQUISITE, "1002", null);

        GraphView d1 = store.findSubgraph(NodeType.STUDENT, "20210001", 1, 500);
        GraphView d2 = store.findSubgraph(NodeType.STUDENT, "20210001", 2, 500);
        assertTrue(d2.getNodes().size() >= d1.getNodes().size(), "2 跳至少覆盖 1 跳");
        assertEquals(1, ((Number) d1.getStats().get("depth")).intValue());
        assertEquals(2, ((Number) d2.getStats().get("depth")).intValue());
    }

    @Test
    @DisplayName("子图查询：limit 生效并标记 truncated")
    void subgraphRespectsLimit() {
        for (int i = 0; i < 10; i++) {
            store.upsertNode(NodeType.COURSE, String.valueOf(2000 + i), node("课" + i, "1"));
            store.upsertEdge(NodeType.STUDENT, "20210001", RelationType.TAKES, String.valueOf(2000 + i), null);
        }
        GraphView view = store.findSubgraph(NodeType.STUDENT, "20210001", 1, 5);
        assertTrue(view.getEdges().size() <= 5, "limit 必须生效");
        assertEquals(Boolean.TRUE, view.getStats().get("truncated"));
    }

    @Test
    @DisplayName("查询不存在的中心节点抛 40002")
    void missingCenterThrows() {
        BizException e = assertThrows(BizException.class,
                () -> store.findSubgraph(NodeType.STUDENT, "99999", 1, 100));
        assertEquals(40002, e.getCode());
    }

    @Test
    @DisplayName("加载算法快照时保留节点属性（推荐与标签接口依赖它）")
    void snapshotKeepsAttributes() {
        GraphSnapshot snapshot = store.loadSnapshot(null, List.of("TAKES"), 0);
        assertEquals("张三", snapshot.getAttributes("S:20210001").get("name"));
        assertEquals("1", snapshot.getAttributes("S:20210001").get("deptId"));
    }

    @Test
    @DisplayName("删除节点会连带删除其全部关系")
    void deleteNodeCascadesEdges() {
        store.upsertEdge(NodeType.STUDENT, "20210001", RelationType.TAKES, "1001", null);
        long edgesBefore = store.counts().get("edges");
        store.deleteNode(NodeType.STUDENT, "20210001");
        assertTrue(store.counts().get("edges") < edgesBefore);
    }
}
