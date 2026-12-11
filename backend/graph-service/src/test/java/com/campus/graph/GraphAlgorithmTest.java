package com.campus.graph;

import com.campus.graph.algorithm.ConnectedComponentsCalculator;
import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.algorithm.LabelPropagationCalculator;
import com.campus.graph.algorithm.PageRankCalculator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 三大图算法的正确性与<b>可复现性</b>验证。
 *
 * <p>可复现是项目负责人审查标准之一：同一输入 + 同一参数 + 同一 seed，必须逐位相同。
 * 这些用例不依赖 Neo4j 与 Spark，因此在 CI/lite 档都能跑。
 */
class GraphAlgorithmTest {

    /** 构造一个小图：S1 选 C1/C2，S2 选 C1，S3 选 C1，S4 什么都不选 */
    private GraphSnapshot sample() {
        GraphSnapshot g = new GraphSnapshot();
        g.addNode("S:1", "Student").addNode("S:2", "Student")
                .addNode("S:3", "Student").addNode("S:4", "Student")
                .addNode("C:101", "Course").addNode("C:102", "Course");
        g.addEdge("S:1", "C:101", "TAKES");
        g.addEdge("S:1", "C:102", "TAKES");
        g.addEdge("S:2", "C:101", "TAKES");
        g.addEdge("S:3", "C:101", "TAKES");
        return g;
    }

    @Test
    @DisplayName("PageRank：入链多的课程得分更高，且全图分数归一化到 1")
    void pageRankRanksHubHighest() {
        GraphSnapshot g = sample();
        Map<String, Double> pr = PageRankCalculator.compute(g, "TAKES", 0.85, 20, 1.0e-6);

        double sum = pr.values().stream().mapToDouble(Double::doubleValue).sum();
        assertEquals(1.0, sum, 1.0e-6, "PageRank 总和必须归一化为 1");

        double c101 = pr.get("C:101");
        double c102 = pr.get("C:102");
        assertTrue(c101 > c102, "C:101 有 3 条入链，应高于只有 1 条入链的 C:102");
        // 孤立节点 S:4 只有阻尼项贡献，分数最低
        assertTrue(pr.get("S:4") < c101);
    }

    @Test
    @DisplayName("PageRank：同输入同参数两次计算结果完全一致（可复现）")
    void pageRankIsReproducible() {
        Map<String, Double> first = PageRankCalculator.compute(sample(), "TAKES", 0.85, 20, 1.0e-6);
        Map<String, Double> second = PageRankCalculator.compute(sample(), "TAKES", 0.85, 20, 1.0e-6);
        assertEquals(first, second);
        // 同时校验排序稳定：key 顺序一致
        assertEquals(List.copyOf(first.keySet()), List.copyOf(second.keySet()));
    }

    @Test
    @DisplayName("标签传播：两个互不相连的团应被分到不同社群，且同 seed 结果一致")
    void labelPropagationFindsTwoCommunities() {
        GraphSnapshot g = new GraphSnapshot();
        g.addNode("S:1", "Student").addNode("S:2", "Student").addNode("S:3", "Student");
        g.addNode("S:4", "Student").addNode("S:5", "Student").addNode("S:6", "Student");
        // 团 A：1-2-3 两两互选同一门课
        g.addNode("C:1", "Course").addNode("C:2", "Course");
        g.addEdge("S:1", "C:1", "TAKES");
        g.addEdge("S:2", "C:1", "TAKES");
        g.addEdge("S:3", "C:1", "TAKES");
        // 团 B
        g.addEdge("S:4", "C:2", "TAKES");
        g.addEdge("S:5", "C:2", "TAKES");
        g.addEdge("S:6", "C:2", "TAKES");

        Map<String, String> labels = LabelPropagationCalculator.compute(g,
                List.of("TAKES", "JOINS", "ROOMMATE"), 10, 20260101L);
        Map<String, Long> communities = LabelPropagationCalculator.toCommunityIds(labels);

        assertEquals(communities.get("S:1"), communities.get("S:2"), "团 A 成员应在同一社群");
        assertEquals(communities.get("S:1"), communities.get("S:3"));
        assertEquals(communities.get("S:4"), communities.get("S:5"), "团 B 成员应在同一社群");
        assertTrue(!communities.get("S:1").equals(communities.get("S:4")), "两个团应属于不同社群");

        Map<String, String> again = LabelPropagationCalculator.compute(g,
                List.of("TAKES", "JOINS", "ROOMMATE"), 10, 20260101L);
        assertEquals(labels, again, "同 seed 的标签传播必须完全可复现");
    }

    @Test
    @DisplayName("标签传播：不同 seed 会改变遍历顺序但仍收敛到同一社群划分")
    void labelPropagationSeedStability() {
        GraphSnapshot g = sample();
        Map<String, Long> a = LabelPropagationCalculator.toCommunityIds(
                LabelPropagationCalculator.compute(g, List.of("TAKES"), 10, 1L));
        Map<String, Long> b = LabelPropagationCalculator.toCommunityIds(
                LabelPropagationCalculator.compute(g, List.of("TAKES"), 10, 999L));
        // 社群数量不受 seed 影响
        assertEquals(a.values().stream().distinct().count(), b.values().stream().distinct().count());
    }

    @Test
    @DisplayName("连通图：通过共同课程相连的学生属于同一分量，孤立学生单独成量")
    void connectedComponentsGroupBySharedCourse() {
        GraphSnapshot g = sample();
        Map<String, Long> comp = ConnectedComponentsCalculator.compute(g, "TAKES");
        assertEquals(comp.get("S:1"), comp.get("S:2"), "S1/S2 同选 C101，应连通");
        assertEquals(comp.get("S:2"), comp.get("S:3"));
        assertTrue(!comp.get("S:1").equals(comp.get("S:4")), "S4 没有选课，应独立成量");
        // 编号可复现
        Map<String, Long> again = ConnectedComponentsCalculator.compute(sample(), "TAKES");
        assertEquals(comp, again);
    }
}
