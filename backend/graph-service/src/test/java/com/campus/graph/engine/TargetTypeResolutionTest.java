package com.campus.graph.engine;

import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.RelationTypeRef;
import com.campus.graph.domain.SceneRelationTypeRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 终点类型唯一性自检。
 *
 * <p>钉住一个容易反复踩的约定：多候选终点的关系，存储层猜不出该用哪个类型，
 * 必须由执行器显式传 toType。
 * 没有这条约束时，猜错的表现是「关系端点不存在」——
 * 补出来的 id 指向了另一个类型的节点，排查时容易误以为是数据没灌进来。
 */
class TargetTypeResolutionTest {

    /** 供拼接用的最小类型引用。用匿名类而不是桩框架：这里只需要标签与 id 拼接两个行为。 */
    private static GraphTypeRef type(String label, String prefix) {
        return new GraphTypeRef() {
            @Override public String getLabel() { return label; }
            @Override public String getCnName() { return label; }
            @Override public String globalId(Object rawId) { return prefix + ":" + rawId; }
            @Override public String keyProperty() { return label.substring(0, 1).toLowerCase() + label.substring(1) + "Id"; }
        };
    }

    @Test
    @DisplayName("单候选终点：resolveTo 给出唯一答案，旧路径可安全推断")
    void singleTargetIsUnambiguous() {
        GraphTypeRef dept = type("Dept", "D");
        RelationTypeRef rel = new SceneRelationTypeRef("IN_DEPT", "所属院系",
                List.of("course"), List.of("dept"), dept);

        assertEquals(dept, rel.resolveTo(), "单候选终点应直接给出该类型");
        assertFalse(com.campus.graph.dao.InMemoryGraphStore.needsExplicitTargetType(rel),
                "单候选终点不该被标记为需要显式类型");
    }

    @Test
    @DisplayName("多候选终点：resolveTo 返回 null，必须显式传类型")
    void multipleTargetsRequireExplicitType() {
        GraphTypeRef runner = type("ErrandRunner", "R");
        RelationTypeRef rel = new SceneRelationTypeRef("GUARANTEES", "担保",
                List.of("guarantor"), List.of("runner", "requester"), runner);

        assertNull(rel.resolveTo(),
                "多候选终点时 resolveTo 必须返回 null，不能替调用方挑一个");
        assertTrue(com.campus.graph.dao.InMemoryGraphStore.needsExplicitTargetType(rel),
                "多候选终点必须被标记为需要显式类型，否则写入会把边连到错的类型上");
    }
}
