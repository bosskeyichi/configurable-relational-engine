package com.campus.graph.controller;

import com.campus.graph.common.R;
import com.campus.graph.domain.GraphView;
import com.campus.graph.dto.CommunityVO;
import com.campus.graph.dto.CourseRankVO;
import com.campus.graph.dto.CrossSceneQueryRequest;
import com.campus.graph.dto.GraphQueryRequest;
import com.campus.graph.dto.StudentTagVO;
import com.campus.graph.service.AlgoService;
import com.campus.graph.service.CrossSceneQueryService;
import com.campus.graph.service.GraphQueryService;
import jakarta.validation.Valid;
import com.campus.graph.service.GraphNodeCatalogService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 图查询与图谱数据接口（docs/API契约.md §4.1-§4.4、§4.8）。
 */
@RestController
@RequestMapping("/api/graph")
public class GraphController {

    private final GraphQueryService queryService;
    private final AlgoService algoService;
    private final CrossSceneQueryService crossSceneQueryService;
    /** 按类型列节点用；与 /admin/node-catalog 共用同一个服务，只是鉴权通道不同。 */
    private final GraphNodeCatalogService nodeCatalogService;

    public GraphController(GraphQueryService queryService, AlgoService algoService,
                           CrossSceneQueryService crossSceneQueryService,
                           GraphNodeCatalogService nodeCatalogService) {
        this.queryService = queryService;
        this.algoService = algoService;
        this.crossSceneQueryService = crossSceneQueryService;
        this.nodeCatalogService = nodeCatalogService;
    }

    /**
     * §4.1 图谱数据（G6 取数）：depth≤2、limit≤500（ADR-01）。
     *
     * <p>带 asOf 时返回"截至该时刻"的视图：只含当时已建立且尚未关闭的边，
     * 属性也只含当时已经写入的值。asOf 为空时行为与改造前完全一致。
     *
     * <p>asOf 从 {@link GraphQueryRequest} 读，与 depth/limit 同处校验：
     * 挂在方法参数上会让入参校验分裂两处，缺一个校验点就多一处口径漂移。
     */
    @GetMapping("/graph")
    public R<GraphView> graph(@Valid GraphQueryRequest req) {
        return R.ok(queryService.queryAsOf(req));
    }

    /** §4.2 学生图标签 */
    @GetMapping("/student/{studentId}/tags")
    public R<StudentTagVO> studentTags(@PathVariable String studentId) {
        return R.ok(algoService.studentTags(studentId));
    }

    /** §4.3 课程影响力榜（PageRank 落库结果） */
    @GetMapping("/rank/courses")
    public R<List<CourseRankVO>> courseRank(@RequestParam(required = false) Integer top,
                                            @RequestParam(required = false) Long deptId) {
        return R.ok(algoService.courseRank(top, deptId));
    }

    /** §4.4 社群分布（标签传播结果） */
    @GetMapping("/communities")
    public R<List<CommunityVO>> communities() {
        return R.ok(algoService.communities());
    }

    /**
     * §4.17 跨场景只读联合查询。
     *
     * <p>一次请求查同一租户下的多个场景，每条结果按 {@code sceneId} 分开标注，
     * 不混成一份无法区分来源的数据。
     *
     * <p><b>租户边界不放宽</b>：租户来自网关注入的 {@code X-Tenant-Id}，
     * 入参里没有租户字段。跨场景是能力扩展，不是边界放宽——
     * 入参一旦能指定租户，越权就只差改一个字符串。
     *
     * <p>权限见契约 §4.17 的矩阵：ADMIN 与 TEACHER/COUNSELOR 可跨场景（各自受数据范围约束），
     * STUDENT 不可——学生的数据范围是 SELF，跨场景查询会绕开按班级/院系的收敛。
     */
    @GetMapping("/cross-scene")
    public R<Map<String, Object>> crossScene(@Valid CrossSceneQueryRequest req) {
        return R.ok(crossSceneQueryService.query(req));
    }

    /**
     * 按类型列节点（只读，走 JWT，不需要内部令牌）。
     *
     * <p>为什么单独开这一条而不是复用 /admin/node-catalog：那个入口要 X-Internal-Token，
     * 是给运维与 ai-service 回填向量用的，浏览器拿不到令牌。
     * 但页面确实需要「图里一共有哪些项目/员工」——只按一个中心点取两跳子图，
     * 连通性不覆盖全部节点，汇总会少算（实测 3 个项目只显示 2 个）。
     *
     * <p>只读、只给类型与业务主键，不给全量属性：属性按需从子图取，避免一次吐出整张图。
     */
    @GetMapping("/nodes")
    public R<Map<String, Object>> nodes(
            @RequestParam(required = false) String nodeType,
            @RequestParam(required = false, defaultValue = "1") int page,
            @RequestParam(required = false, defaultValue = "500") int size) {
        return R.ok(nodeCatalogService.page(nodeType, page, size));
    }

    /**
     * 按类型的节点计数（只读，走 JWT，不需要内部令牌）。
     *
     * <p>为什么再开一条：图谱页的实体下拉要显示「学生 62 个节点」这类计数，
     * 而原来只有一个 /admin/node-catalog/stats —— 那个入口要 ADMIN 角色或内部令牌，
     * 学生/员工/医生打开图谱页时它返回 403，控制台留一条红色错误，
     * 下拉里也永远没有计数。
     *
     * <p>只给「类型 + 计数」，不吐节点明细，与 /nodes 的边界一致。
     */
    @GetMapping("/node-catalog/stats")
    public R<java.util.Map<String, Object>> nodeCatalogStats() {
        return R.ok(nodeCatalogService.stats());
    }

    /** 图规模概览：供大屏 graphSummary（API §7）与健康检查使用 */
    @GetMapping("/overview")
    public R<Map<String, Object>> overview() {
        return R.ok(queryService.overview());
    }
}
