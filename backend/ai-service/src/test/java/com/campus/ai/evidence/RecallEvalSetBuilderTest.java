package com.campus.ai.evidence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 召回评估集构造（链路侧支撑；判分归 RECALL 任务）。
 *
 * <p>钉住三件事：抽样确定性（否则两次门禁分数不可比）、
 * 引用可反解（否则判分时对不上表里的行）、
 * 正例与无关项的来源可解释（否则"准确率"没有含义）。
 */
class RecallEvalSetBuilderTest {

    private final RecallEvalSetBuilder builder = new RecallEvalSetBuilder();

    private static GraphNodeCatalogClient.CatalogNode node(String type, long id, Map<String, Object> props) {
        return new GraphNodeCatalogClient.CatalogNode(type + ":" + id, type, id, props);
    }

    private List<GraphNodeCatalogClient.CatalogNode> sample() {
        List<GraphNodeCatalogClient.CatalogNode> nodes = new ArrayList<>();
        for (long i = 1; i <= 5; i++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("deptName", "计算机学院");
            nodes.add(node("Student", 20210000 + i, p));
        }
        for (long i = 1; i <= 3; i++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("credit", 2);
            nodes.add(node("Course", 1000 + i, p));
        }
        return nodes;
    }

    @Test
    @DisplayName("确定性：同一份输入两次构造出完全相同的样本")
    void deterministic() {
        RecallEvalSetBuilder.EvalSet a = builder.build(sample(), 10, 2);
        RecallEvalSetBuilder.EvalSet b = builder.build(sample(), 10, 2);

        assertEquals(a.cases().size(), b.cases().size());
        for (int i = 0; i < a.cases().size(); i++) {
            assertEquals(a.cases().get(i).caseId(), b.cases().get(i).caseId());
            assertEquals(a.cases().get(i).queryNodeRef(), b.cases().get(i).queryNodeRef());
            assertEquals(a.cases().get(i).relevantRefs(), b.cases().get(i).relevantRefs());
        }
        assertEquals(true, a.summary().get("deterministic"));
    }

    @Test
    @DisplayName("正例全部同类型且不含查询节点自身；无关项全部异类型")
    void relevantAndIrrelevant() {
        RecallEvalSetBuilder.EvalSet set = builder.build(sample(), 10, 2);

        assertFalse(set.cases().isEmpty());
        for (RecallEvalSetBuilder.EvalCase c : set.cases()) {
            assertEquals(2, c.relevantRefs().size());
            for (String ref : c.relevantRefs()) {
                String[] parts = RecallEvalSetBuilder.parseRef(ref);
                assertNotNull(parts);
                assertEquals(c.queryNodeType(), parts[0], "正例必须同类型");
                assertFalse(ref.equals(c.queryNodeRef()), "正例不能是查询节点自己");
            }
            for (String ref : c.irrelevantRefs()) {
                String[] parts = RecallEvalSetBuilder.parseRef(ref);
                assertNotNull(parts);
                assertFalse(c.queryNodeType().equals(parts[0]), "无关项必须异类型");
            }
        }
    }

    @Test
    @DisplayName("引用格式 Type#id 可反解，与 PG 两列一一对应")
    void refRoundTrip() {
        String[] parts = RecallEvalSetBuilder.parseRef("Student#20210001");
        assertNotNull(parts);
        assertEquals("Student", parts[0]);
        assertEquals("20210001", parts[1]);

        assertNull(RecallEvalSetBuilder.parseRef("Student20210001"));
        assertNull(RecallEvalSetBuilder.parseRef("#1"));
        assertNull(RecallEvalSetBuilder.parseRef("S#"));
        assertNull(RecallEvalSetBuilder.parseRef(null));
    }

    @Test
    @DisplayName("maxCases 生效；单节点类型被丢弃并写明原因")
    void limitsAndDrops() {
        List<GraphNodeCatalogClient.CatalogNode> nodes = sample();
        nodes.add(node("Club", 1, Map.of()));
        RecallEvalSetBuilder.EvalSet set = builder.build(nodes, 3, 2);

        assertEquals(3, set.cases().size());
        assertTrue(set.dropped().stream().anyMatch(d -> d.contains("Club")),
                "只有 1 个节点的类型无法构造同类正例，必须记入 dropped");
    }

    @Test
    @DisplayName("空目录：返回空样本并写明原因，不抛异常")
    void emptyCatalog() {
        RecallEvalSetBuilder.EvalSet set = builder.build(List.of(), 10, 3);
        assertTrue(set.cases().isEmpty());
        assertFalse(set.dropped().isEmpty());
        assertEquals(0, set.summary().get("cases"));
    }

    @Test
    @DisplayName("判据声明里必须写明它不等价于语义正确，防止被当成准确率")
    void criterionIsHonest() {
        RecallEvalSetBuilder.EvalSet set = builder.build(sample(), 1, 2);
        assertFalse(set.cases().isEmpty());
        String criterion = set.cases().get(0).criterion();
        assertTrue(criterion.contains("不等于语义理解正确"));
    }
}
