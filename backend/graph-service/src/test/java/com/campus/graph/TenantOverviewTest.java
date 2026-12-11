package com.campus.graph;

import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.AuditOperationDao;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.engine.TenantContext;
import com.campus.graph.service.TenantOverviewService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/**
 * 跨租户运营看板（K-06）：全局聚合正确、审计留痕、普通用户/无令牌拒绝、租户内视图隔离。
 *
 * <p>四组用例对应四条验收项，一条不缺：
 * <ol>
 *   <li><b>聚合正确</b>——每个租户的数字必须来自"在它自己的上下文里算"，</li>
 *   <li><b>审计留痕</b>——一次调用一条 TENANT_OVERVIEW 记录，带被查租户列表；</li>
 *   <li><b>普通用户/无令牌拒绝</b>——ADMIN 角色也拒，这是 K-06 的核心；</li>
 *   <li><b>租户内视图看不到别家</b>——普通图查询在 A 租户下取不到 B 的节点。</li>
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TenantOverviewTest {

    private static final String PATH = "/api/graph/admin/tenants/overview";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TenantOverviewService service;

    @Autowired
    private GraphStore graphStore;

    @Autowired
    private AuditOperationDao auditDao;

    @Autowired
    private GraphProperties props;

    private String token() {
        return props.getSync().getInternalToken();
    }

    /** 平台级审计记在 default 名下，读写都要显式进这个租户上下文。 */
    private List<Map<String, Object>> recentAudit(int limit) {
        return TenantContext.callAs(TenantContext.DEFAULT, () -> auditDao.recent(limit));
    }

    @BeforeEach
    void setUp() {
        auditDao.deleteAll();
    }

    @AfterEach
    void tearDown() {
        // ThreadLocal 不清理会把租户带到下一个用例，与 TenantFilter 的 finally 同理
        TenantContext.clear();
    }

    // ---------------------------------------------------------------- 1. 全局聚合正确

    @Test
    @DisplayName("K-06-01 全局聚合：逐租户一行 + 总和等于各行之和")
    void aggregateMatchesPerTenantRows() {
        Map<String, Object> out = service.overview(List.of("default", "t2"), "internal-token");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("tenants");
        @SuppressWarnings("unchecked")
        Map<String, Object> agg = (Map<String, Object>) out.get("aggregate");

        assertEquals(2, rows.size());
        // 每笔必须带 tenantId：平台方要按租户追责，只有总数等于没有信息
        assertEquals("default", rows.get(0).get("tenantId"));
        assertEquals("t2", rows.get(1).get("tenantId"));

        // 字段名改成 used*：用量与上限分开后，裸 nodeCount 会被读成"上限"。
        // 这条改名是刻意的破坏性变更，调用方需要同步（见契约 §4.18）。
        long sumNodes = rows.stream().mapToLong(r -> ((Number) r.get("usedNodes")).longValue()).sum();
        assertEquals(sumNodes, ((Number) agg.get("usedNodes")).longValue(), "总和必须等于逐行之和");
        // 边数没有按租户口径的存储方法，如实给 null 而不是拿全库边数充数
        assertTrue(rows.stream().allMatch(r -> r.get("usedEdges") == null));
        assertEquals(2, ((Number) agg.get("tenantCount")).intValue());
        assertEquals("cross-tenant", out.get("scope"));
    }

    @Test
    @DisplayName("K-06-02 各租户数字在各自上下文里取，不串号")
    void perTenantCountsComeFromOwnContext() {
        // 在两个不同租户下写入不同数量的节点，验证聚合不是"用当前租户算一遍再复制"
        TenantContext.runAs("t2", () -> graphStore.upsertNode(com.campus.graph.domain.NodeType.STUDENT,
                com.campus.graph.domain.NodeType.STUDENT.globalId("9001"), Map.of("name", "租户2学生")));

        Map<String, Object> out = service.overview(List.of("default", "t2"), "internal-token");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("tenants");

        long t2Nodes = ((Number) rows.get(1).get("usedNodes")).longValue();
        long defNodes = ((Number) rows.get(0).get("usedNodes")).longValue();
        assertTrue(t2Nodes >= 1, "t2 至少应有刚写入的那 1 个节点");
        // 关键：两个租户的数字是分别算出来的，不是全库数复制两遍。
        // 旧断言「至少 t2 不该是 0」在全库口径下也恒真，证明不了任何事；
        // 改成断言两者不相等——全库口径下它们必然是同一个数（改造前实测都是 225）。
        // 不写成 t2 > default：default 的预置数据比 t2 多，方向会写反。
        assertNotEquals(t2Nodes, defNodes,
                "t2(" + t2Nodes + ") 与 default(" + defNodes + ") 必须不同："
                        + "相等说明又走了全库 counts()");
    }

    @Test
    @DisplayName("K-06-03 不传租户只查 default，不静默扫全平台")
    void defaultsToDefaultTenantOnly() {
        Map<String, Object> out = service.overview(null, "internal-token");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("tenants");
        assertEquals(1, rows.size());
        assertEquals("default", rows.get(0).get("tenantId"));
    }

    @Test
    @DisplayName("K-06-04 非法租户 id 直接拒（40005），不静默跳过")
    void invalidTenantRejected() {
        // 跳过会让调用方以为"这个租户没数据"，实际是 id 写错——报表里最难发现的静默错
        assertThrows(com.campus.graph.common.BizException.class,
                () -> service.overview(List.of("Bad_Tenant!"), "internal-token"));
    }

    // ---------------------------------------------------------------- 2. 审计留痕

    @Test
    @DisplayName("K-06-05 每次调用写一条 TENANT_OVERVIEW 审计，带被查租户列表")
    void auditRecordedWithTenants() {
        service.overview(List.of("default", "t2"), "internal-token");

        // recent 内部也取 TenantContext.get()，读侧同样要显式指定平台租户
        List<Map<String, Object>> recent = TenantContext.callAs(TenantContext.DEFAULT,
                () -> auditDao.recent(10));
        assertEquals(1, recent.size(), "一次调用一条记录，不按租户拆成多条");
        Map<String, Object> row = recent.get(0);
        assertEquals(TenantOverviewService.OP_TENANT_OVERVIEW, row.get("op"));
        assertTrue(((String) row.get("detail")).contains("default"), "detail 必须带被查租户");
        assertTrue(((String) row.get("detail")).contains("t2"));
        assertEquals("read", row.get("mode"), "看板是只读动作");
        // 审计行自身也带 tenantId（列 NOT NULL）
        assertTrue(row.get("tenantId") != null);
    }

    @Test
    @DisplayName("K-06-06 两次调用两条记录：审计不合并、不去重")
    void auditRecordsEveryCall() {
        service.overview(List.of("default"), "internal-token");
        service.overview(List.of("default"), "internal-token");
        assertEquals(2, TenantContext.callAs(TenantContext.DEFAULT, () -> auditDao.recent(10)).size(),
                "每次调用都要留痕");
    }

    // ---------------------------------------------------------------- 3. 无令牌 / 普通用户 / ADMIN 全部拒绝

    @Test
    @DisplayName("K-06-07 无令牌访问跨租户看板 → 30003")
    void noTokenRejected() throws Exception {
        mockMvc.perform(get(PATH))
                .andExpect(jsonPath("$.code").value(30003));
    }

    @Test
    @DisplayName("K-06-08 普通用户角色 → 30003")
    void normalUserRejected() throws Exception {
        mockMvc.perform(get(PATH)
                        .header("X-User-Roles", "STUDENT,TEACHER")
                        .param("tenantIds", "default"))
                .andExpect(jsonPath("$.code").value(30003));
    }

    @Test
    @DisplayName("K-06-09 ADMIN 角色也拒 → 30003（跨租户是平台权限，不是管理员权限）")
    void adminRoleAlsoRejected() throws Exception {
        // 这是 K-06 与单租户 admin 的分水岭：后者 ADMIN 可过（t12 双通道），
        // 前者必须拒——否则"某个客户的管理员"就成了"所有客户的管理员"
        mockMvc.perform(get(PATH)
                        .header("X-User-Roles", "ADMIN")
                        .param("tenantIds", "default"))
                .andExpect(jsonPath("$.code").value(30003));
    }

    @Test
    @DisplayName("K-06-10 正确内部令牌 → 200 且返回聚合结构")
    void validTokenAllowed() throws Exception {
        mockMvc.perform(get(PATH)
                        .header("X-Internal-Token", token())
                        .param("tenantIds", "default,t2"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.scope").value("cross-tenant"))
                .andExpect(jsonPath("$.data.tenants").isArray())
                .andExpect(jsonPath("$.data.aggregate.tenantCount").value(2));
    }

    // ---------------------------------------------------------------- 4. 租户内视图看不到别家

    @Test
    @DisplayName("K-06-11 租户内视图隔离：t2 写入的节点在 default 上下文里查不到")
    void tenantIsolationOnRead() {
        String gid = TenantContext.callAs("t2",
                () -> com.campus.graph.domain.NodeType.STUDENT.globalId("9500"));
        TenantContext.runAs("t2", () -> graphStore.upsertNode(
                com.campus.graph.domain.NodeType.STUDENT, gid, Map.of("name", "t2专属")));

        // 在 default 上下文里按业务 id 找，应当找不到（前缀不匹配）
        String defaultGid = TenantContext.callAs("default",
                () -> com.campus.graph.domain.NodeType.STUDENT.globalId("9500"));
        assertFalse(TenantContext.callAs("default",
                        () -> graphStore.nodeExists(com.campus.graph.domain.NodeType.STUDENT, defaultGid)),
                "default 租户不该看见 t2 的节点");
        assertTrue(TenantContext.callAs("t2",
                        () -> graphStore.nodeExists(com.campus.graph.domain.NodeType.STUDENT, gid)),
                "t2 自己要看得到");
    }
}
