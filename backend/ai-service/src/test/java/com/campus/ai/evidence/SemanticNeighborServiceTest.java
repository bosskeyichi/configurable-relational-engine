package com.campus.ai.evidence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 语义邻居召回（§104 E2-4 附加①）。
 *
 * <p>两条必须成立的性质：查询对象自己要排除掉（否则 top1 永远是自己的回声），
 * 排除之后返回数量仍要够 topK（否则界面上"相似的人"会莫名少一个）。
 */
class SemanticNeighborServiceTest {

    private static SemanticNeighborService service() {
        SemanticNeighborService s = new SemanticNeighborService(new VectorIndex());
        s.register("S:1", "Student", "1", new double[]{1, 0, 0}, Map.of());
        s.register("S:2", "Student", "2", new double[]{0.95, 0.1, 0}, Map.of());
        s.register("S:3", "Student", "3", new double[]{0.8, 0.2, 0}, Map.of());
        s.register("C:1001", "Course", "1001", new double[]{0, 1, 0}, Map.of());
        return s;
    }

    @Test
    @DisplayName("找到同向的邻居，分数按相似度降序")
    void ranksSimilarStudents() {
        List<SemanticNeighborService.Neighbor> got =
                service().neighbors(new double[]{1, 0, 0}, Set.of(), 3, 0.1d);

        assertEquals(3, got.size());
        assertEquals("S:1", got.get(0).refId());
        assertTrue(got.get(0).score() >= got.get(1).score());
        assertTrue(got.get(1).score() >= got.get(2).score());
    }

    @Test
    @DisplayName("排除自己后不会把自己当邻居，且返回数量仍补满 topK")
    void excludesSelfAndRefills() {
        List<SemanticNeighborService.Neighbor> got =
                service().neighbors(new double[]{1, 0, 0}, "S:1", 2, 0.0d);

        assertEquals(2, got.size(), "排除自己后仍要补满 2 条，不能只返回 1 条");
        assertFalse(got.stream().anyMatch(n -> n.refId().equals("S:1")), "自己不能出现在邻居里");
        assertEquals("S:2", got.get(0).refId());
    }

    @Test
    @DisplayName("阈值拦弱相关：正交方向的不返回")
    void filtersWeakNeighbors() {
        List<SemanticNeighborService.Neighbor> got =
                service().neighbors(new double[]{1, 0, 0}, Set.of(), 10, 0.5d);

        assertTrue(got.stream().noneMatch(n -> n.refId().equals("C:1001")), "正交课程不该被当成相似同学");
    }

    @Test
    @DisplayName("按主体类型分组，组内仍按分数降序")
    void groupsBySubjectType() {
        SemanticNeighborService s = service();
        Map<String, List<SemanticNeighborService.Neighbor>> grouped =
                s.groupByType(s.neighbors(new double[]{1, 0, 0}, Set.of(), 4, -1d));

        assertTrue(grouped.containsKey("Student"));
        assertTrue(grouped.containsKey("Course"));
        assertEquals("S:1", grouped.get("Student").get(0).refId());
    }

    @Test
    @DisplayName("空输入返回空，不抛异常")
    void emptyInput() {
        SemanticNeighborService s = service();
        assertTrue(s.groupByType(List.of()).isEmpty(), "空输入分组应为空表");
        assertEquals(0, new SemanticNeighborService(new VectorIndex())
                .neighbors(new double[]{1, 0}, Set.of(), 3, 0.3d).size());
    }
}
