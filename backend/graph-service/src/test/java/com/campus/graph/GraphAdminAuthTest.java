package com.campus.graph;

import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/**
 * 管理端接口鉴权单测：内部令牌或 ADMIN 双通道（第四轮 S-01～S-06 的服务侧一半）。
 *
 * <p>与网关那半边（{@code AuthGlobalFilterTest}）的分工：那边证明"网关拦得住"，
 * 这边证明"即使绕过网关直连 8084，控制器自己也拦得住"。两道防线任一缺失都应有用例变红——
 * 网关规则走 Nacos 热更新，一次配置回滚就能把它打开，控制器里的校验是代码里的硬约束。
 *
 * <p>X-User-Roles 在真实链路里由网关注入并覆盖，客户端伪造无效；这里直接带头模拟"网关已放行 ADMIN"。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GraphAdminAuthTest {

    private static final String ADMIN_PATH = "/api/graph/admin/demo";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private GraphStore graphStore;

    @Autowired
    private GraphProperties props;

    private String token() {
        return props.getSync().getInternalToken();
    }

    @BeforeEach
    void clearGraph() {
        if (graphStore instanceof com.campus.graph.dao.InMemoryGraphStore mem) {
            mem.clear();
        }
    }

    // ---------- 普通用户与无凭证：拒绝 ----------

    @Test
    @DisplayName("S-06 四个写接口逐个验证：无凭证一律 30003")
    void allWriteEndpointsRequireCredential() throws Exception {
        // 不只看 /demo 一个：漏配一个方法就等于留了一个没锁的门，
        // 而"随机抽查一个"这种测法恰好查不到漏配的那个。
        mockMvc.perform(post("/api/graph/admin/demo").param("studentCount", "20"))
                .andExpect(jsonPath("$.code").value(30003));
        mockMvc.perform(post("/api/graph/admin/backfill-observed-at"))
                .andExpect(jsonPath("$.code").value(30003));
        mockMvc.perform(post("/api/graph/admin/import")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(jsonPath("$.code").value(30003));
        mockMvc.perform(post("/api/graph/admin/clear").param("confirm", "YES"))
                .andExpect(jsonPath("$.code").value(30003));
    }

    @Test
    @DisplayName("S-04 普通用户角色（STUDENT）→ 30003，双通道不等于放开给登录用户")
    void normalUserRolesRejected() throws Exception {
        mockMvc.perform(post(ADMIN_PATH)
                        .header("X-User-Roles", "STUDENT")
                        .param("studentCount", "20"))
                .andExpect(jsonPath("$.code").value(30003));
        mockMvc.perform(post(ADMIN_PATH)
                        .header("X-User-Roles", "TEACHER,COUNSELOR")
                        .param("studentCount", "20"))
                .andExpect(jsonPath("$.code").value(30003));
    }

    @Test
    @DisplayName("S-02 错误内部令牌同样 30003")
    void wrongTokenRejected() throws Exception {
        mockMvc.perform(post("/api/graph/admin/clear")
                        .header("X-Internal-Token", "wrong-token")
                        .param("confirm", "YES"))
                .andExpect(jsonPath("$.code").value(30003));
    }

    @Test
    @DisplayName("拒绝发生在写入之前：无凭证调用后图规模不变")
    void rejectionHappensBeforeWrite() throws Exception {
        long nodesBefore = graphStore.counts().get("nodes");

        mockMvc.perform(post("/api/graph/admin/demo").param("studentCount", "50"))
                .andExpect(jsonPath("$.code").value(30003));
        mockMvc.perform(post("/api/graph/admin/clear").param("confirm", "YES"))
                .andExpect(jsonPath("$.code").value(30003));

        // 灌图与清图都是写操作；本条挡住"先执行再校验"这类实现
        assertEquals(nodesBefore, graphStore.counts().get("nodes"), "未授权请求不得改变图规模");
    }

    // ---------- 两条通道各自放行 ----------

    @Test
    @DisplayName("S-03 正确内部令牌可执行（运维脚本通道）")
    void validTokenWorks() throws Exception {
        mockMvc.perform(post(ADMIN_PATH)
                        .header("X-Internal-Token", token())
                        .param("studentCount", "20"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.studentCount").value(20));
    }

    @Test
    @DisplayName("S-04 ADMIN 角色可执行（管理员通道，项目负责人确认的双通道之一）")
    void adminRoleWorks() throws Exception {
        mockMvc.perform(post(ADMIN_PATH)
                        .header("X-User-Roles", "ADMIN")
                        .param("studentCount", "20"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.studentCount").value(20));
    }

    @Test
    @DisplayName("S-04 多角色用户（STUDENT,ADMIN）可执行，按词元比对不按前缀")
    void multiRoleWithAdminWorks() throws Exception {
        mockMvc.perform(post(ADMIN_PATH)
                        .header("X-User-Roles", "STUDENT,ADMIN")
                        .param("studentCount", "20"))
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("角色头按逗号切分后逐词比对：SUPERADMIN 不算 ADMIN")
    void superAdminStringIsNotAdmin() throws Exception {
        // 子串匹配会把 "SUPERADMIN"、"ADMIN_READONLY" 之类误判为管理员，
        // 这类角色名一旦存在就是提权口子，必须按词元精确比对。
        mockMvc.perform(post(ADMIN_PATH)
                        .header("X-User-Roles", "SUPERADMIN")
                        .param("studentCount", "20"))
                .andExpect(jsonPath("$.code").value(30003));
        mockMvc.perform(post(ADMIN_PATH)
                        .header("X-User-Roles", "ADMIN_READONLY")
                        .param("studentCount", "20"))
                .andExpect(jsonPath("$.code").value(30003));
    }

    @Test
    @DisplayName("令牌值来自配置且测试环境已配置（防止配置缺失导致断言假绿）")
    void tokenConfiguredInTestProfile() {
        // 若 application-test.yml 忘配令牌，上面几条"30003"用例依然全绿，
        // 但 validTokenWorks 会红——本条把原因直接说清楚，省一次排查。
        assertFalse(token() == null || token().isBlank(), "测试 profile 必须显式配置 graph.sync.internal-token");
    }
}
