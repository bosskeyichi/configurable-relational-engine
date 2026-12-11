package com.campus.graph;

import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RecommendItem;
import com.campus.graph.domain.RelationType;
import com.campus.graph.service.GraphBulkLoadService;
import com.campus.graph.service.GraphRecommendService;
import com.campus.graph.support.FakeGraphResultDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 推荐服务测试：验证架构 §6.3 的四步逻辑
 * （相似同学 → 已选未选差集 → PageRank 加权 → 过滤与理由）。
 */
class GraphRecommendServiceTest {

    private InMemoryGraphStore store;
    private GraphRecommendService service;

    @BeforeEach
    void setUp() {
        store = new InMemoryGraphStore();
        FakeGraphResultDao resultDao = new FakeGraphResultDao();
        GraphProperties props = new GraphProperties();
        GraphBulkLoadService bulk = new GraphBulkLoadService(store, resultDao, props);
        service = new GraphRecommendService(bulk, resultDao, props);

        // 架构 §6.3 第 1 步要求"共享 ≥2 门课程"才算相似同学：
        // S1、S2、S3 共同选了 C0/C1 两门课 => 互为相似同学；
        // S2、S3 还选了 C2（机器学习），S1 没选 => 应被推荐；
        // S4 与 S1 没有共同课程，只选了 C3 => 不参与，C3 也不应被推荐。
        node("20210001", "S1", "1");
        node("20210002", "S2", "1");
        node("20210003", "S3", "1");
        node("20210004", "S4", "2");
        store.upsertNode(NodeType.COURSE, "1000", course("程序设计", "1"));
        store.upsertNode(NodeType.COURSE, "1001", course("高等数学", "1"));
        store.upsertNode(NodeType.COURSE, "1002", course("机器学习", "1"));
        store.upsertNode(NodeType.COURSE, "1003", course("大学物理", "2"));

        store.upsertEdge(NodeType.STUDENT, "20210001", RelationType.TAKES, "1000", null);
        store.upsertEdge(NodeType.STUDENT, "20210001", RelationType.TAKES, "1001", null);
        store.upsertEdge(NodeType.STUDENT, "20210002", RelationType.TAKES, "1000", null);
        store.upsertEdge(NodeType.STUDENT, "20210002", RelationType.TAKES, "1001", null);
        store.upsertEdge(NodeType.STUDENT, "20210003", RelationType.TAKES, "1000", null);
        store.upsertEdge(NodeType.STUDENT, "20210003", RelationType.TAKES, "1001", null);
        store.upsertEdge(NodeType.STUDENT, "20210002", RelationType.TAKES, "1002", null);
        store.upsertEdge(NodeType.STUDENT, "20210003", RelationType.TAKES, "1002", null);
        store.upsertEdge(NodeType.STUDENT, "20210004", RelationType.TAKES, "1003", null);
    }

    private void node(String id, String name, String deptId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("deptId", deptId);
        store.upsertNode(NodeType.STUDENT, id, m);
    }

    private Map<String, Object> course(String name, String deptId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("deptId", deptId);
        return m;
    }

    @Test
    @DisplayName("推荐：返回相似同学选过、而目标学生未选的课程")
    void recommendsCoursesChosenBySimilarStudents() {
        List<RecommendItem> items = service.recommendCourses("20210001", 10);
        assertFalse(items.isEmpty(), "应有推荐结果");
        assertEquals(1002L, items.get(0).getTargetId(), "机器学习是两位相似同学都选的课，应排第一");
        assertEquals("机器学习", items.get(0).getTargetName(), "推荐项必须带课程中文名");
        assertTrue(items.get(0).getReason().contains("同学"), "推荐理由必须可解释");
    }

    @Test
    @DisplayName("推荐：已选课程不重复推荐，无相似同学选的课也不出现")
    void doesNotRecommendAlreadyTakenCourse() {
        List<RecommendItem> items = service.recommendCourses("20210001", 10);
        assertTrue(items.stream().noneMatch(i -> i.getTargetId() == 1001L), "已修课程不应出现在推荐里");
        assertTrue(items.stream().noneMatch(i -> i.getTargetId() == 1003L), "无相似同学选的课也不应出现");
    }

    @Test
    @DisplayName("推荐：top 参数生效，且得分归一化到 0-1")
    void respectsTopAndNormalizesScore() {
        List<RecommendItem> items = service.recommendCourses("20210001", 1);
        assertEquals(1, items.size());
        assertTrue(items.get(0).getScore() > 0 && items.get(0).getScore() <= 1.0);
    }

    @Test
    @DisplayName("推荐：社团推荐走同一套逻辑（JOINS 边），不推荐自己已加入的社团")
    void recommendsClubs() {
        store.upsertNode(NodeType.CLUB, "301", Map.of("name", "算法社"));
        store.upsertEdge(NodeType.STUDENT, "20210002", RelationType.JOINS, "301", null);
        List<RecommendItem> items = service.recommendClubs("20210002", 5);
        assertTrue(items.stream().noneMatch(i -> i.getTargetId() == 301L), "已加入的社团不应推荐给自己");
    }
}
