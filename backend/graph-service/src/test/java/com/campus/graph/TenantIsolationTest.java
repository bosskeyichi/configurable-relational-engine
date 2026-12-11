package com.campus.graph;

import com.campus.graph.algorithm.GraphSnapshot;
import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.DataScopeFilter;
import com.campus.graph.config.TenantFilter;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphIds;
import com.campus.graph.domain.GraphView;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RelationType;
import com.campus.graph.engine.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 多租户 id 隔离（docs/第七轮多租户配置隔离设计.md §6.1 C-01～C-06、§6.2 G-01～G-08）。
 *
 * <p>本类的重点是 G-03：两个租户写同一个业务 id 必须落成两个节点。
 * 这条不成立的话，前缀只是"看起来加了"，实际仍在互相覆盖。
 */
class TenantIsolationTest {

    private InMemoryGraphStore store;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        store = new InMemoryGraphStore();
    }

    @AfterEach
    void tearDown() {
        // ThreadLocal 泄漏会让后续用例继承上一个租户，必须清
        TenantContext.clear();
    }

    private static Map<String, Object> props(String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        return m;
    }

    // ---------------------------------------------------------------- C-01～C-06

    @Test
    @DisplayName("C-01 不设上下文：图 id 按 default 处理，与改造前逐字节一致")
    void defaultTenantWithoutContext() {
        assertEquals("S:1", GraphIds.apply("S:1"));
        assertEquals(NodeType.STUDENT.globalId(1), "S:1");
        assertEquals(NodeType.COURSE.globalId("1001"), "C:1001");
        assertEquals(TenantContext.DEFAULT, TenantContext.currentOrDefault());
    }

    @Test
    @DisplayName("C-02 未设置上下文直接调严格读取：抛异常，不静默落 default")
    void strictGetThrowsWhenUnset() {
        IllegalStateException e = assertThrows(IllegalStateException.class, TenantContext::get);
        assertTrue(e.getMessage().contains("租户上下文未设置"));
        // 数据范围判定必须走这条严格路径
        assertThrows(IllegalStateException.class, () -> DataScopeFilter.scopedId(NodeType.STUDENT, "1"));
    }

    @Test
    @DisplayName("C-03 请求结束清理：下一个请求不继承上一个租户")
    void contextClearedAfterRequest() {
        TenantContext.set("t2");
        assertEquals("t2", TenantContext.get());
        TenantContext.clear();
        assertThrows(IllegalStateException.class, TenantContext::get);
        assertEquals(TenantContext.DEFAULT, TenantContext.currentOrDefault());
    }

    @Test
    @DisplayName("C-04 非法租户 id：set 拒绝，不产生脏前缀")
    void invalidTenantRejected() {
        for (String bad : List.of("", "T2", "2t", "t 2", "t2|S", "租户", "a".repeat(33))) {
            assertFalse(TenantContext.isValid(bad), "应判为非法：" + bad);
            assertThrows(IllegalArgumentException.class, () -> TenantContext.set(bad));
        }
        assertTrue(TenantContext.isValid("t2"));
        assertTrue(TenantContext.isValid("default"));
        assertTrue(TenantContext.isValid("t_2-x"));
    }

    @Test
    @DisplayName("C-05 runAs 后台任务：作用域内生效，出作用域失效")
    void runAsScopesTenant() {
        TenantContext.runAs("t2", () -> assertEquals("t2", TenantContext.get()));
        assertThrows(IllegalStateException.class, TenantContext::get, "出作用域应回到未设置状态");

        // 嵌套：内层结束后恢复外层，而不是把外层租户弄丢
        TenantContext.runAs("t2", () -> {
            TenantContext.runAs("t3", () -> assertEquals("t3", TenantContext.get()));
            assertEquals("t2", TenantContext.get());
        });
        // 带返回值版本
        assertEquals("t2|S:1", TenantContext.callAs("t2", () -> GraphIds.apply("S:1")));
    }

    @Test
    @DisplayName("C-06 网关未带租户头：按 default 处理，与改造前一致")
    void missingHeaderFallsBackToDefault() throws Exception {
        // 直接驱动过滤器：无头 -> default；有头 -> 该租户；非法 -> 40005
        // 签名密钥注入为固定值：这条用例本身要验的是"带头就取该租户"，
        // 签名校验的失败分支在 TenantSignatureTest 里单独覆盖
        String secret = "test-secret";
        TenantFilter filter = new TenantFilter(() -> secret);
        String[] seen = new String[1];
        filter.doFilter(request(null, null), response(new StringBuilder()), (req, res) -> seen[0] = TenantContext.get());
        assertEquals("default", seen[0]);

        filter.doFilter(request("t2", com.campus.graph.config.TenantSignature.sign(secret, "t2")),
                response(new StringBuilder()), (req, res) -> seen[0] = TenantContext.get());
        assertEquals("t2", seen[0]);

        // 请求结束后上下文已清理
        assertThrows(IllegalStateException.class, TenantContext::get);

        StringBuilder body = new StringBuilder();
        filter.doFilter(request("BAD ID", null), response(body), (req, res) -> seen[0] = "SHOULD_NOT_RUN");
        assertNotEquals("SHOULD_NOT_RUN", seen[0], "非法租户不应进入后续链路");
        assertTrue(body.toString().contains(String.valueOf(ErrorCode.TENANT_INVALID.getCode())),
                "响应体要带 40005：" + body);
    }

    private static jakarta.servlet.http.HttpServletRequest request(String tenant, String signature) {
        return new org.springframework.mock.web.MockHttpServletRequest() {
            @Override
            public String getHeader(String name) {
                if (TenantFilter.TENANT_HEADER.equalsIgnoreCase(name)) {
                    return tenant;
                }
                return TenantFilter.SIGNATURE_HEADER.equalsIgnoreCase(name) ? signature : null;
            }
        };
    }

    /** 用真实 MockHttpServletResponse 而不是自造 writer：响应头与编码都要跟着走过滤器真实路径。 */
    private static org.springframework.mock.web.MockHttpServletResponse response(StringBuilder sink) {
        return new org.springframework.mock.web.MockHttpServletResponse() {
            @Override
            public java.io.PrintWriter getWriter() {
                return new java.io.PrintWriter(new java.io.Writer() {
                    @Override
                    public void write(char[] buf, int off, int len) {
                        sink.append(buf, off, len);
                    }

                    @Override
                    public void flush() {
                    }

                    @Override
                    public void close() {
                    }
                });
            }
        };
    }

    // ---------------------------------------------------------------- G-01～G-08

    @Test
    @DisplayName("G-01 default 租户 id 形状：S:1，与改造前逐字节相同")
    void defaultIdShape() {
        TenantContext.set(TenantContext.DEFAULT);
        assertEquals("S:1", NodeType.STUDENT.globalId(1));
        assertEquals("S:1", GraphIds.apply("S:1"));
        assertEquals("", DataScopeFilter.tenantPrefix());
    }

    @Test
    @DisplayName("G-02 非 default 租户 id 形状：租户 + 竖线 + 原 id")
    void tenantIdShape() {
        TenantContext.set("t2");
        assertEquals("t2|S:1", NodeType.STUDENT.globalId(1));
        assertEquals("t2|S:1", GraphIds.apply("S:1"));
        assertEquals("S:1", GraphIds.stripTenant("t2|S:1"));
        assertEquals("1", GraphIds.businessIdOf("t2|S:1"));
        assertEquals("t2", GraphIds.tenantOf("t2|S:1"));
        // 竖线不与业务 id 的冒号冲突：拆一次就够
        assertEquals("S:1:2", GraphIds.stripTenant(GraphIds.apply("S:1:2")));
    }

    @Test
    @DisplayName("G-03 同业务 id 两租户共存：两个节点，互不覆盖")
    void sameIdInTwoTenantsCoexist() {
        TenantContext.runAs("t2", () -> store.upsertNode(NodeType.STUDENT, "20210001", props("t2 的学生")));
        TenantContext.runAs("t3", () -> store.upsertNode(NodeType.STUDENT, "20210001", props("t3 的学生")));
        store.upsertNode(NodeType.STUDENT, "20210001", props("默认租户的学生"));

        assertEquals(3L, store.counts().get("nodes"), "同一业务 id 在三个租户下应落成三个节点");
        assertEquals("t2 的学生", TenantContext.callAs("t2",
                () -> store.nodeProps(NodeType.STUDENT, "20210001").get("name")));
        assertEquals("t3 的学生", TenantContext.callAs("t3",
                () -> store.nodeProps(NodeType.STUDENT, "20210001").get("name")));
        assertEquals("默认租户的学生", store.nodeProps(NodeType.STUDENT, "20210001").get("name"));
    }

    @Test
    @DisplayName("G-04 跨租户写入：40004 拒绝")
    void crossTenantWriteRejected() {
        TenantContext.runAs("t2", () -> {
            BizException e = assertThrows(BizException.class,
                    () -> store.upsertNode(NodeType.STUDENT, "t3|S:1", props("越界")));
            assertEquals(ErrorCode.CROSS_TENANT_WRITE.getCode(), e.getCode());
            assertTrue(e.getMessage().contains("t3"));
        });
        // 被拒绝的写入不应留下任何节点
        assertEquals(0L, store.counts().get("nodes"));
    }

    @Test
    @DisplayName("G-05 跨租户查询：查不到对方节点，不报错（按本租户内不存在处理）")
    void crossTenantQueryMisses() {
        TenantContext.runAs("t3", () -> store.upsertNode(NodeType.STUDENT, "20210001", props("t3 的学生")));
        TenantContext.runAs("t2", () -> {
            assertTrue(store.nodeProps(NodeType.STUDENT, "20210001").isEmpty(), "查不到对方的节点");
            BizException e = assertThrows(BizException.class,
                    () -> store.findSubgraph(NodeType.STUDENT, "20210001", 1, 10));
            assertEquals(ErrorCode.TARGET_NOT_FOUND.getCode(), e.getCode(), "当作本租户内不存在处理");
        });
    }

    @Test
    @DisplayName("G-06 边隔离：两端必须同租户，跨租户的边被拒绝")
    void edgeRequiresSameTenant() {
        TenantContext.runAs("t3", () -> {
            store.upsertNode(NodeType.STUDENT, "20210001", props("t3 学生"));
            store.upsertNode(NodeType.COURSE, "1001", props("t3 课程"));
        });
        TenantContext.runAs("t2", () -> {
            store.upsertNode(NodeType.STUDENT, "20210001", props("t2 学生"));
            // 目标课程只在 t3 存在，按 t2 前缀查不到 -> 写入失败
            assertFalse(store.upsertEdge(NodeType.STUDENT, "20210001", RelationType.TAKES, "1001", null),
                    "对方租户的端点不能被当作本租户的端点");

            // 显式传对方租户的 id 直接拒绝
            BizException e = assertThrows(BizException.class,
                    () -> store.upsertEdge(NodeType.STUDENT, "20210001", RelationType.TAKES, "t3|C:1001", null));
            assertEquals(ErrorCode.CROSS_TENANT_WRITE.getCode(), e.getCode());
        });
    }

    @Test
    @DisplayName("G-07 快照加载：只返回本租户节点")
    void snapshotOnlyOwnTenant() {
        TenantContext.runAs("t2", () -> store.upsertNode(NodeType.STUDENT, "20210001", props("t2 学生")));
        TenantContext.runAs("t3", () -> store.upsertNode(NodeType.STUDENT, "20210001", props("t3 学生")));
        store.upsertNode(NodeType.STUDENT, "20210001", props("默认学生"));

        GraphSnapshot t2 = TenantContext.callAs("t2", () -> store.loadSnapshot(List.of("Student"), null, 0));
        assertEquals(1, t2.nodeCount(), "t2 的快照只能有自己那一个节点");
        assertTrue(t2.nodeIdsOfType("Student").stream().allMatch(id -> id.startsWith("t2|")));

        GraphSnapshot def = store.loadSnapshot(List.of("Student"), null, 0);
        assertEquals(1, def.nodeCount(), "默认租户快照不应带出带前缀的节点");
        assertFalse(def.nodeIdsOfType("Student").stream().anyMatch(id -> id.contains("|")));
    }

    @Test
    @DisplayName("G-08 子图与算法路径：BFS 不被租户竖线前缀打断")
    void subgraphWorksWithTenantPrefix() {
        // 边 key 若仍用竖线分段，t2|S:1 会被拆成两段，这条用例就会挂
        TenantContext.runAs("t2", () -> {
            store.upsertNode(NodeType.STUDENT, "20210001", props("s"));
            store.upsertNode(NodeType.COURSE, "1001", props("c"));
            assertTrue(store.upsertEdge(NodeType.STUDENT, "20210001", RelationType.TAKES, "1001", null));
        });
        TenantContext.runAs("t2", () -> {
            GraphView view = store.findSubgraph(NodeType.STUDENT, "20210001", 1, 10);
            assertEquals(2, view.getNodes().size(), "中心节点 + 一跳邻居");
            assertEquals(1, view.getEdges().size());
            assertEquals("t2|S:20210001", view.getEdges().get(0).getSource());
            assertEquals("t2|C:1001", view.getEdges().get(0).getTarget());
        });
    }

    // ---------------------------------------------------------------- DataScopeFilter

    @Test
    @DisplayName("DataScopeFilter：查询前缀注入、跨租户 id 拒绝、审计条件强制")
    void dataScopeFilterResponsibilities() {
        TenantContext.runAs("t2", () -> {
            assertEquals("t2|S:1", DataScopeFilter.scopedId(NodeType.STUDENT, "1"));
            assertEquals("t2|S:1", DataScopeFilter.scopedId(NodeType.STUDENT, "S:1"));
            assertEquals("t2|S:1", DataScopeFilter.scopedId(NodeType.STUDENT, "t2|S:1"));
            assertThrows(BizException.class, () -> DataScopeFilter.scopedId(NodeType.STUDENT, "t3|S:1"));

            // 审计条件：默认取当前租户；非默认租户不能指定别人
            assertEquals("t2", DataScopeFilter.auditTenant(null));
            assertThrows(BizException.class, () -> DataScopeFilter.auditTenant("t3"));
        });
        TenantContext.runAs(TenantContext.DEFAULT, () -> {
            assertEquals("default", DataScopeFilter.auditTenant(null));
            // 默认租户可以走显式跨租户入口
            assertEquals("t2", DataScopeFilter.auditTenant("t2"));
        });
    }

    @Test
    @DisplayName("id 归属判定：default 只认无前缀，其它租户只认自己的前缀")
    void ownershipCheck() {
        TenantContext.runAs(TenantContext.DEFAULT, () -> {
            assertTrue(GraphIds.ownedBy("S:1", "default"));
            assertFalse(GraphIds.ownedBy("t2|S:1", "default"));
        });
        assertTrue(GraphIds.ownedBy("t2|S:1", "t2"));
        assertFalse(GraphIds.ownedBy("t2|S:1", "t3"));
        assertFalse(GraphIds.ownedBy("t3|S:1", "t2"));
    }

}
