package com.campus.graph.service;

import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.NodeType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 图节点目录（ai-service 回填语义向量时的节点来源）。
 *
 * <p>用真实的 {@link InMemoryGraphStore} 而不是桩：分页切片、类型过滤、
 * 属性透传三处都与存储的 id 形状强相关（{@code S:1} / {@code t2|S:1}），
 * 桩掉存储就等于把最容易错的地方替换成了假设。
 */
class GraphNodeCatalogServiceTest {

    private InMemoryGraphStore store;
    private GraphNodeCatalogService service;

    @BeforeEach
    void setUp() {
        store = new InMemoryGraphStore();
        service = new GraphNodeCatalogService(store, new GraphProperties());
        for (int i = 1; i <= 7; i++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("name", "学生" + i);
            p.put("deptId", String.valueOf(i % 3));
            store.upsertNode(NodeType.STUDENT, String.valueOf(20210000 + i), p);
        }
        for (int i = 1; i <= 3; i++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("credit", 2 + i % 3);
            store.upsertNode(NodeType.COURSE, String.valueOf(1000 + i), p);
        }
    }

    @Test
    @DisplayName("分页：total 是全量，items 是当前页；totalPages 按 size 算")
    void pagesCorrectly() {
        Map<String, Object> page1 = service.page(null, 1, 5);

        assertEquals(10L, page1.get("total"));
        // total 与 totalPages 都是 long（分页统计口径），断言必须用 long 字面量：
        // assertEquals(int, Long) 永远不相等，写成 int 会得到一条"看起来对却永远红"的断言。
        assertEquals(2L, page1.get("totalPages"));
        assertEquals(5, ((List<?>) page1.get("items")).size());
        assertEquals(false, page1.get("snapshotTruncated"));
    }

    @Test
    @DisplayName("第二页取到剩余的条目，两页不重叠")
    void secondPageHasRemainder() {
        List<?> p1 = (List<?>) service.page(null, 1, 5).get("items");
        List<?> p2 = (List<?>) service.page(null, 2, 5).get("items");

        assertEquals(5, p1.size());
        assertEquals(5, p2.size());
        // 用 globalId 集合断言不重叠，比逐条比对位置更稳
        java.util.Set<String> ids1 = new java.util.HashSet<>();
        for (Object o : p1) {
            ids1.add(String.valueOf(((Map<?, ?>) o).get("globalId")));
        }
        for (Object o : p2) {
            assertFalse(ids1.contains(String.valueOf(((Map<?, ?>) o).get("globalId"))),
                    "两页不能有重复节点");
        }
    }

    @Test
    @DisplayName("按类型过滤：只返回该标签，total 也随之收敛")
    void filtersByType() {
        Map<String, Object> courses = service.page("Course", 1, 500);

        assertEquals(3L, courses.get("total"));
        for (Object o : (List<?>) courses.get("items")) {
            assertEquals("Course", ((Map<?, ?>) o).get("nodeType"));
        }
    }

    @Test
    @DisplayName("超出末页返回空 items，不抛异常（翻页到边界是正常请求）")
    void beyondLastPageIsEmpty() {
        Map<String, Object> page = service.page(null, 99, 5);
        assertTrue(((List<?>) page.get("items")).isEmpty());
        assertEquals(10L, page.get("total"));
    }

    @Test
    @DisplayName("size 超过上限被收敛到 MAX_PAGE_SIZE，并在出参里反映实际 size")
    void clampsSize() {
        Map<String, Object> page = service.page(null, 1, 9999);
        assertEquals(GraphNodeCatalogService.MAX_PAGE_SIZE, page.get("size"));
    }

    @Test
    @DisplayName("属性透传：props 里的业务字段带出来，且不含存储内部的 __label/__id")
    void passesPropsWithoutInternals() {
        Map<String, Object> page = service.page("Student", 1, 1);
        Map<?, ?> item = (Map<?, ?>) ((List<?>) page.get("items")).get(0);
        Map<?, ?> props = (Map<?, ?>) item.get("props");

        assertNotNull(props);
        assertTrue(props.containsKey("deptId"), "分组属性必须带出，回填拼语义文本要用");
        assertFalse(props.containsKey("__label"), "存储内部字段不该出现在对外属性里");
        assertFalse(props.containsKey("__id"));
        // globalId 保留完整形式，调用方自己剥业务 id
        assertTrue(String.valueOf(item.get("globalId")).startsWith("S:"));
    }

    @Test
    @DisplayName("stats：按类型分布与总数，供回填前后核对")
    void statsReportDistribution() {
        Map<String, Object> stats = service.stats();

        // nodeCount 是 int（快照内节点数），不是 long：与 total 的类型不同是有意的，
        // 前者来自 GraphSnapshot.nodeCount()，后者来自分页统计。
        assertEquals(10, stats.get("nodeCount"));
        Map<?, ?> byType = (Map<?, ?>) stats.get("byType");
        assertEquals(7, byType.get("Student"));
        assertEquals(3, byType.get("Course"));
        assertEquals(5000, stats.get("maxNodes"));
    }

    @Test
    @DisplayName("空图：返回 0 条而不是报错（尚未灌图是合法状态）")
    void emptyGraphIsNotError() {
        store.clear();
        Map<String, Object> page = service.page(null, 1, 10);
        assertEquals(0L, page.get("total"));
        assertTrue(((List<?>) page.get("items")).isEmpty());
        assertEquals(0, service.stats().get("nodeCount"));
    }
}
