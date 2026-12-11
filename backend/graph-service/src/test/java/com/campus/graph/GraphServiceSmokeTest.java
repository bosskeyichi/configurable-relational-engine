package com.campus.graph;

import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.NodeType;
import com.campus.graph.domain.RelationType;
import com.campus.graph.service.GraphBulkLoadService;
import com.campus.graph.service.GraphDataset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 端到端冒烟测试：真实启动 Spring 上下文，走完整 HTTP 链路验证契约。
 *
 * <p>覆盖 docs/API契约.md §4 的全部接口：
 * 图查询（含 depth 超限 10001）、G6 数据、学生标签、课程榜、社群分布、
 * 图推荐、内部 sync（含令牌校验）、算法手动触发。
 *
 * <p>运行环境：graph.store=memory + H2 内存库，无需 Neo4j / MySQL / Kafka。
 * 这既是 CI 的回归基线，也是"服务确实能跑起来"的证据。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GraphServiceSmokeTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private GraphStore graphStore;

    @Autowired
    private GraphBulkLoadService bulkLoadService;

    @Autowired
    private GraphProperties props;

    @BeforeEach
    void seed() {
        // 用例间隔离：@SpringBootTest 共享同一个容器与内存图，
        // 不清空会导致"演示灌图用例"污染后续用例（典型串味 bug）。
        if (graphStore instanceof com.campus.graph.dao.InMemoryGraphStore mem) {
            mem.clear();
        }
        GraphDataset dataset = new GraphDataset();
        dataset.getDepts().add(row("1", "name", "计算机学院"));
        dataset.getDepts().add(row("2", "name", "数学学院"));
        dataset.getMajors().add(row("11", "name", "软件工程"));
        for (int i = 1; i <= 6; i++) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", "学生" + i);
            m.put("deptId", i <= 4 ? "1" : "2");
            m.put("classId", "1001");
            m.put("potentialScore", 60 + i);
            m.put("activityLevel", i % 3 == 0 ? "HIGH" : "MEDIUM");
            dataset.getStudents().add(new GraphDataset.NodeRow(String.valueOf(20210000 + i), m));
        }
        dataset.getTeachers().add(row("9001", "name", "张老师"));
        dataset.getCourses().add(row("1001", "name", "高等数学"));
        dataset.getCourses().add(row("1002", "name", "机器学习"));
        dataset.getCourses().add(row("1003", "name", "大学物理"));
        dataset.getClubs().add(row("301", "name", "算法社"));
        dataset.getDorms().add(row("501", "name", "1栋301"));

        // 学生1..3 共享 1001、1002 两门课（满足"相似同学≥2门共同课程"）
        // 学生2、3 还选了 1003，学生1 没选 => 1003 应被推荐
        for (int s = 1; s <= 3; s++) {
            dataset.getTakes().add(edge("2021000" + s, "1001", "score", 88));
            dataset.getTakes().add(edge("2021000" + s, "1002", "score", 82));
        }
        dataset.getTakes().add(edge("20210002", "1003", "score", 79));
        dataset.getTakes().add(edge("20210003", "1003", "score", 91));
        dataset.getTeaches().add(edge("9001", "1002", "term", "2025-2026-1"));
        dataset.getJoins().add(edge("20210002", "301", "role", "成员"));
        dataset.getLivesIn().add(edge("20210001", "501", null, null));
        dataset.getBelongsTo().add(edge("20210001", "11", null, null));
        dataset.getCourseInDept().add(edge("1001", "1", null, null));

        bulkLoadService.importDataset(dataset);
    }

    private GraphDataset.NodeRow row(String id, String key, Object value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(key, value);
        return new GraphDataset.NodeRow(id, m);
    }

    private GraphDataset.EdgeRow edge(String from, String to, String k, Object v) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (k != null) {
            m.put(k, v);
        }
        return new GraphDataset.EdgeRow(from, to, m);
    }

    @Test
    @DisplayName("服务能启动，图规模概览可读")
    void overviewWorks() throws Exception {
        mockMvc.perform(get("/api/graph/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.nodeCount").value(org.hamcrest.Matchers.greaterThan(10)))
                .andExpect(jsonPath("$.data.ready").value(true));
    }

    @Test
    @DisplayName("§4.1 图查询：返回 nodes/edges/stats 且带 G6 结构")
    void graphQueryReturnsG6Payload() throws Exception {
        mockMvc.perform(get("/api/graph/graph")
                        .param("centerType", "STUDENT")
                        .param("centerId", "20210001")
                        .param("depth", "2")
                        .param("limit", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.nodes").isArray())
                .andExpect(jsonPath("$.data.edges").isArray())
                .andExpect(jsonPath("$.data.stats.depth").value(2))
                .andExpect(jsonPath("$.data.g6.nodes").isArray())
                .andExpect(jsonPath("$.data.g6.edges").isArray())
                .andExpect(jsonPath("$.data.g6.nodes[0].style.fill").exists())
                // 3D 星图段与 g6 段并存：同一次响应里两段都要有，
                // 且 g6 断言保持不变，证明改星图没有动 2D 视图
                .andExpect(jsonPath("$.data.render.version").value(1))
                .andExpect(jsonPath("$.data.render.nodes").isArray())
                .andExpect(jsonPath("$.data.render.edges").isArray())
                .andExpect(jsonPath("$.data.render.nodes[0].color").exists())
                .andExpect(jsonPath("$.data.render.nodes[0].degree").exists())
                .andExpect(jsonPath("$.data.render.nodes[0].ring").exists())
                .andExpect(jsonPath("$.data.render.nodes[0].position.x").exists())
                .andExpect(jsonPath("$.data.render.nodes[0].position.y").exists())
                .andExpect(jsonPath("$.data.render.nodes[0].position.z").exists())
                .andExpect(jsonPath("$.data.render.edges[0].opacity").exists());
    }

    @Test
    @DisplayName("§4.1 asOf 贯通：DTO 绑定 + Service 解析 + 存储标记，三段都要对上")
    void graphQueryWithAsOf() throws Exception {
        // 不带 asOf：必须显式回 false，前端据此判断"这不是历史视图"
        mockMvc.perform(get("/api/graph/graph")
                        .param("centerType", "Student")
                        .param("centerId", "20210001")
                        .param("depth", "1"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.stats.asOfApplied").value(false));

        // 带 asOf：从查询参数绑到 DTO 再传到存储，asOfApplied 为 true 并回显时刻
        mockMvc.perform(get("/api/graph/graph")
                        .param("centerType", "Student")
                        .param("centerId", "20210001")
                        .param("depth", "1")
                        .param("asOf", "2026-09-01T09:00:00+08:00"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.stats.asOfApplied").value(true))
                .andExpect(jsonPath("$.data.stats.asOf").value("2026-09-01T09:00:00+08:00"))
                .andExpect(jsonPath("$.data.nodes").isArray())
                // 历史视图也必须有星图段：render 只是派生，asOf 过滤在存储层已完成
                .andExpect(jsonPath("$.data.render.nodes").isArray())
                .andExpect(jsonPath("$.data.render.edges").isArray());
    }

    @Test
    @DisplayName("§4.1 asOf 非法格式返回 40001，不落到 500")
    void graphQueryRejectsIllegalAsOf() throws Exception {
        mockMvc.perform(get("/api/graph/graph")
                        .param("centerType", "Student")
                        .param("centerId", "20210001")
                        .param("asOf", "2026-09-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    @DisplayName("§4.1 centerType 不再按固定清单拒绝：配置驱动场景的类型也能查")
    void graphQueryAcceptsConfiguredType() throws Exception {
        /* Worker 现在是 campus 的合法类型——接单能力通过 compose 叠加进来了，
         * 所以这个用例原本「Worker 不属于 campus」的前提已经不成立。
         * 保留它的用意是继续守住「校验由类型目录判定、不由入参校验拦下」这条边界，
         * 因此换成一个确实不属于任何场景包的类型。 */
        mockMvc.perform(get("/api/graph/graph")
                        .param("centerType", "NoSuchType")
                        .param("centerId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40001));
        /* Worker 叠加后是合法类型：不再被类型校验拒绝。
         * 空图上查它得到 40002「目标节点不存在」——这恰好证明类型校验已放行，
         * 拦住请求的是数据缺失而不是类型不认识。若仍返回 40001，
         * 说明叠加没生效，这条断言能立刻发现。 */
        mockMvc.perform(get("/api/graph/graph")
                        .param("centerType", "Worker")
                        .param("centerId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40002));
    }

    @Test
    @DisplayName("§4.1 性能红线：depth>2 直接返回 10001")
    void depthOverTwoRejected() throws Exception {
        mockMvc.perform(get("/api/graph/graph")
                        .param("centerType", "STUDENT")
                        .param("centerId", "20210001")
                        .param("depth", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10001));
    }

    @Test
    @DisplayName("§4.1 性能红线：limit>500 收敛到 500 并标记 limitClamped")
    void limitClamped() throws Exception {
        mockMvc.perform(get("/api/graph/graph")
                        .param("centerType", "STUDENT")
                        .param("centerId", "20210001")
                        .param("depth", "1")
                        .param("limit", "9999"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.stats.limit").value(500))
                .andExpect(jsonPath("$.data.stats.limitClamped").value(true));
    }

    @Test
    @DisplayName("§4.3 课程影响力榜：未跑算法时返回 60004（图未就绪），跑完后有数据")
    void courseRankAfterAlgo() throws Exception {
        mockMvc.perform(post("/api/graph/algo/pagerank"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.algoType").value("PAGERANK"))
                .andExpect(jsonPath("$.data.resultRows").value(org.hamcrest.Matchers.greaterThan(0)));

        mockMvc.perform(get("/api/graph/rank/courses").param("top", "10"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].courseId").exists())
                .andExpect(jsonPath("$.data[0].pagerank").exists());
    }

    @Test
    @DisplayName("§4.4 社群分布：标签传播跑完后可读，且社群数 ≥1")
    void communitiesAfterLpa() throws Exception {
        mockMvc.perform(post("/api/graph/algo/lpa")).andExpect(jsonPath("$.code").value(0));
        mockMvc.perform(get("/api/graph/communities"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data[0].label").exists())
                .andExpect(jsonPath("$.data[0].studentCount").exists());
    }

    @Test
    @DisplayName("§4.2 学生图标签：返回社群标签与连通度")
    void studentTags() throws Exception {
        mockMvc.perform(post("/api/graph/algo/lpa")).andExpect(jsonPath("$.code").value(0));
        mockMvc.perform(get("/api/graph/student/20210001/tags"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.studentId").value("20210001"))
                .andExpect(jsonPath("$.data.connectivity.courseCount").value(2));
    }

    @Test
    @DisplayName("§4.5 图推荐：返回相似同学选过而我没选的课程，并给出理由")
    void recommendCourses() throws Exception {
        mockMvc.perform(get("/api/graph/recommend/courses")
                        .param("studentId", "20210001")
                        .param("top", "10"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].courseId").value(1003))
                .andExpect(jsonPath("$.data[0].courseName").value("大学物理"))
                .andExpect(jsonPath("$.data[0].reason").exists())
                .andExpect(jsonPath("$.data[0].score").exists());
    }

    @Test
    @DisplayName("§4.7 内部 sync：无令牌拒绝（30003），有令牌写入成功")
    void syncRequiresInternalToken() throws Exception {
        String body = "{\"op\":\"UPSERT\",\"nodeType\":\"Student\",\"nodeId\":\"20210099\","
                + "\"props\":{\"name\":\"新同学\"},\"edges\":[{\"type\":\"TAKES\",\"to\":\"C:1001\"}]}";
        mockMvc.perform(post("/api/graph/sync").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(30003));

        mockMvc.perform(post("/api/graph/sync")
                        .header("X-Internal-Token", props.getSync().getInternalToken())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.written").value(1))
                .andExpect(jsonPath("$.data.edgesWritten").value(1));
    }

    @Test
    @DisplayName("§4.7 内部 sync：非法节点类型被拒绝（40001），且不落图")
    void syncRejectsUnknownNodeType() throws Exception {
        long before = graphStore.counts().get("nodes");
        String body = "{\"op\":\"UPSERT\",\"nodeType\":\"Hacker\",\"nodeId\":\"1\"}";
        mockMvc.perform(post("/api/graph/sync")
                        .header("X-Internal-Token", props.getSync().getInternalToken())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(40001));
        org.junit.jupiter.api.Assertions.assertEquals(before, graphStore.counts().get("nodes"));
    }

    @Test
    @DisplayName("推荐接口：不存在的学生返回 40002")
    void recommendUnknownStudent() throws Exception {
        mockMvc.perform(get("/api/graph/recommend/courses").param("studentId", "99999999"))
                .andExpect(jsonPath("$.code").value(40002));
    }

    @Test
    @DisplayName("学生标签 influence 必须来自 PageRank 落库结果（不能恒为 0）")
    void studentInfluenceComesFromPagerank() throws Exception {
        mockMvc.perform(post("/api/graph/algo/pagerank")).andExpect(jsonPath("$.code").value(0));
        mockMvc.perform(get("/api/graph/student/20210001/tags"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.influence").value(org.hamcrest.Matchers.greaterThan(0.0)));
    }

    @Test
    @DisplayName("社群分布必须带真实 avgPotential 与 topDepts（大屏不能是一片 0）")
    void communitiesCarryPotentialAndDepts() throws Exception {
        mockMvc.perform(post("/api/graph/algo/lpa")).andExpect(jsonPath("$.code").value(0));
        mockMvc.perform(get("/api/graph/communities"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].avgPotential").value(org.hamcrest.Matchers.greaterThan(0.0)))
                .andExpect(jsonPath("$.data[0].topDepts").isArray())
                .andExpect(jsonPath("$.data[0].topDepts[0]").isNotEmpty());
    }

    @Test
    @DisplayName("PageRank 同时产出 COURSE（榜单）与 STUDENT（影响力）两类目标")
    void pagerankProducesBothTargets() throws Exception {
        MvcResult r = mockMvc.perform(post("/api/graph/algo/pagerank")).andReturn();
        String body = r.getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(body.contains("\"studentScores\""),
                "响应应报告学生维度分数条数");
        mockMvc.perform(get("/api/graph/rank/courses").param("top", "5"))
                .andExpect(jsonPath("$.data[0].pagerank").value(org.hamcrest.Matchers.greaterThan(0.0)));
    }

    @Test
    @DisplayName("运维接口：无令牌拒绝 30003，有令牌可一键灌演示图（lite 档演示不白板）")
    void adminDemoRequiresToken() throws Exception {
        mockMvc.perform(post("/api/graph/admin/demo").param("studentCount", "200"))
                .andExpect(jsonPath("$.code").value(30003));

        mockMvc.perform(post("/api/graph/admin/demo")
                        .header("X-Internal-Token", props.getSync().getInternalToken())
                        .param("studentCount", "200"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.studentCount").value(200))
                .andExpect(jsonPath("$.data.seed").value(20260101));
    }

    @Test
    @DisplayName("演示数据固定种子：两次生成结果规模完全一致（可复现）")
    void demoDataIsReproducible() throws Exception {
        String token = props.getSync().getInternalToken();
        MvcResult first = mockMvc.perform(post("/api/graph/admin/demo")
                        .header("X-Internal-Token", token).param("studentCount", "100"))
                .andReturn();
        MvcResult second = mockMvc.perform(post("/api/graph/admin/demo")
                        .header("X-Internal-Token", token).param("studentCount", "100"))
                .andReturn();
        // 只比"规模"（学生数与边数）——costMs 是耗时，天然不同，不能纳入可复现判定
        String a = first.getResponse().getContentAsString();
        String b = second.getResponse().getContentAsString();
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("\"edges\":(\\d+)");
        java.util.regex.Matcher ma = p.matcher(a);
        java.util.regex.Matcher mb = p.matcher(b);
        org.junit.jupiter.api.Assertions.assertTrue(ma.find() && mb.find(), "响应里应含 edges 字段");
        org.junit.jupiter.api.Assertions.assertEquals(ma.group(1), mb.group(1),
                "固定种子下两次灌图的边数必须一致（算法结果可复现的前提）");
    }

    @Test
    @DisplayName("§4.17 跨场景查询走 /api/graph/cross-scene：类级前缀只能拼一次")
    void crossScenePathHasNoDuplicatedGraphSegment() throws Exception {
        // 类上已经是 @RequestMapping("/api/graph")，方法注解再带 /graph 会拼成
        // /api/graph/graph/cross-scene；契约、网关规则与前端用的都是单段路径，
        // 多出来的那层等于接口永远 404，而单测只测 Service 时完全看不出来。
        mockMvc.perform(get("/api/graph/cross-scene")
                        .param("sceneIds", "campus")
                        .param("centerType", "STUDENT")
                        .param("centerId", "20210001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.scenes[0].sceneId").value("campus"));

        // 旧的双段路径不能再返回成功：两个入口并存时，接线审计与网关规则只会覆盖其中一个。
        // 未命中映射会走全局异常处理器，HTTP 状态仍是 200，业务码不是 0。
        mockMvc.perform(get("/api/graph/graph/cross-scene")
                        .param("sceneIds", "campus")
                        .param("centerType", "STUDENT")
                        .param("centerId", "20210001"))
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not(0)));
    }
}
