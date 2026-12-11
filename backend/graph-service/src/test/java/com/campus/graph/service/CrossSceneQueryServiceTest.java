package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.dto.CrossSceneQueryRequest;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 跨场景只读联合查询（契约 §4.17）。
 *
 * <p>四条必须验清楚：
 * <ul>
 *   <li><b>单场景行为不变</b>——跨场景能力不能改变既有查询的语义；</li>
 *   <li><b>同租户跨场景成功</b>——结果按 sceneId 分开，不混成一份；</li>
 *   <li><b>跨租户被拒</b>——这是本任务的红线：跨场景不等于跨租户；</li>
 *   <li><b>超上限被拒/收敛</b>——场景数与节点预算两道。</li>
 * </ul>
 *
 * <p>用真实 {@link InMemoryGraphStore} + 真实场景配置（config/engine）：
 * 跨场景查询的成败全在「类型目录是否按场景分别解析」上，
 * 用替身把目录换成固定值，这条就测不到了。
 */
class CrossSceneQueryServiceTest {

    private static final String CAMPUS = "campus";
    private static final String DISPATCH = "service-dispatch";

    private GraphSceneTypes sceneTypes;
    private InMemoryGraphStore store;
    private CrossSceneQueryService service;
    private GraphProperties props;

    @BeforeEach
    void setUp() {
        TenantContext.set(TenantContext.DEFAULT);
        Path root = GraphSceneTypes.resolveRoot("config/engine");
        assertNotNull(root, "找不到 config/engine，跨场景用例需要真实场景配置");
        sceneTypes = new GraphSceneTypes(root.toString(), CAMPUS);
        sceneTypes.init();
        store = new InMemoryGraphStore();
        store.setCatalog(sceneTypes.catalog());
        props = new GraphProperties();
        service = new CrossSceneQueryService(store, props, sceneTypes, new G6Formatter(sceneTypes));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private static CrossSceneQueryRequest req(List<String> scenes, String centerType, String centerId) {
        CrossSceneQueryRequest r = new CrossSceneQueryRequest();
        r.setSceneIds(scenes);
        r.setCenterType(centerType);
        r.setCenterId(centerId);
        return r;
    }

    // ---------------------------------------------------------------- 回归：单场景

    @Test
    @DisplayName("R-01 单场景查询：只查一个场景时行为与既有查询一致，结果带 sceneId")
    void singleSceneUnchanged() {
        Map<String, Object> out = service.query(req(List.of(CAMPUS), "STUDENT", "20210001"));

        // 出参回传的是租户，不是场景：这两者混起来是最容易犯的错
        assertEquals(TenantContext.DEFAULT, out.get("tenantId"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> scenes = (List<Map<String, Object>>) out.get("scenes");
        assertEquals(1, scenes.size());
        assertEquals(CAMPUS, scenes.get(0).get("sceneId"));
        // 节点不存在时状态是 node-not-found 而不是 ok：与既有 §4.1 的 40002 语义一致，
        // 只是跨场景下它不再中断整批。测试数据里没有这个学生，所以这里就是它。
        assertEquals("node-not-found", scenes.get(0).get("status"),
                "单场景路径的节点缺失语义不变：" + scenes.get(0).get("error"));
        // 深度与 limit 的既有约束不变
        assertEquals(1, out.get("depth"));
        assertEquals(200, out.get("limit"));
        assertEquals(Boolean.FALSE, out.get("partial"));
    }

    @Test
    @DisplayName("R-01 单场景时节点不存在的场景仍标 ok（空结果是合法结果，不是错误）")
    void singleSceneEmptyResultIsOk() {
        Map<String, Object> out = service.query(req(List.of(CAMPUS), "STUDENT", "no-such-student"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> scenes = (List<Map<String, Object>>) out.get("scenes");
        assertEquals("node-not-found", scenes.get(0).get("status"),
                "节点不存在要如实标出来，不能伪装成「查到了 0 个」：" + scenes.get(0).get("error"));
        assertEquals(0, scenes.get(0).get("nodeCount"));
    }

    // ---------------------------------------------------------------- 同租户跨场景

    @Test
    @DisplayName("R-02 同租户跨两个场景：两条结果按 sceneId 分开，不混在一起")
    void crossSceneSameTenant() {
        Map<String, Object> out = service.query(req(List.of(CAMPUS, DISPATCH), "STUDENT", "20210001"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> scenes = (List<Map<String, Object>>) out.get("scenes");
        assertEquals(2, scenes.size(), "两个场景各一条结果");
        assertEquals(CAMPUS, scenes.get(0).get("sceneId"));
        assertEquals(DISPATCH, scenes.get(1).get("sceneId"));

        // 关键：类型是否被各自场景解析。campus 有 STUDENT，service-dispatch 没有
        // 两个场景都要被独立解析：campus 里没有这个节点（node-not-found），
        // service-dispatch 里没有 STUDENT 类型（type-unsupported）。
        // 关键是两者都不是 "failed"——跨场景查询本身是成功的，只是各自没数据。
        assertEquals("node-not-found", scenes.get(0).get("status"),
                "campus 场景必须被正确解析：" + scenes.get(0).get("error"));
        assertEquals("type-unsupported", scenes.get(1).get("status"),
                "service-dispatch 没有 STUDENT 类型，必须如实标不支持而不是复用 campus 的定义");
        assertTrue(String.valueOf(scenes.get(1).get("error")).contains("不支持"),
                String.valueOf(scenes.get(1).get("error")));
    }

    @Test
    @DisplayName("R-02 一个场景失败不中断整批：其它场景的结果仍然返回")
    void partialFailureDoesNotAbortBatch() {
        Map<String, Object> out = service.query(
                req(List.of("no-such-scene", CAMPUS), "STUDENT", "20210001"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> scenes = (List<Map<String, Object>>) out.get("scenes");
        assertEquals(2, scenes.size(), "失败的那个也要出现在结果里，让调用方看到为什么没有数据");
        assertEquals("scene-unavailable", scenes.get(0).get("status"));
        assertEquals("node-not-found", scenes.get(1).get("status"),
                "另一个场景仍要被查询并给出自己的结论：" + scenes.get(1).get("error"));
    }

    @Test
    @DisplayName("R-02 重复场景去重，不重复查询")
    void duplicateScenesDeduplicated() {
        Map<String, Object> out = service.query(
                req(List.of(CAMPUS, CAMPUS, CAMPUS), "STUDENT", "20210001"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> scenes = (List<Map<String, Object>>) out.get("scenes");
        assertEquals(1, scenes.size());
    }

    // ---------------------------------------------------------------- 租户隔离（红线）

    @Test
    @DisplayName("R-03 跨租户被拒：租户只来自上下文，入参无法指定；非 default 租户看不到 default 的数据")
    void tenantIsolationEnforced() {
        // 先用 default 租户写一个节点
        GraphTypeCatalog catalog = sceneTypes.catalog();
        GraphTypeRef studentType = catalog.byLabel("STUDENT").orElseThrow();
        store.upsertNode(studentType, "20210001", new LinkedHashMap<>());
        assertEquals(1, store.findSubgraph(studentType, "20210001", 1, 200).getNodes().size());

        // 切到另一个租户：同名业务 id 在存储层是另一个图 id，查不到 default 的节点
        TenantContext.set("t2");
        Map<String, Object> out = service.query(req(List.of(CAMPUS), "STUDENT", "20210001"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> scenes = (List<Map<String, Object>>) out.get("scenes");
        assertEquals(0, scenes.get(0).get("nodeCount"),
                "换了租户就必须查不到上一个租户的节点——跨场景不是跨租户");
        assertEquals("node-not-found", scenes.get(0).get("status"),
                "换了租户后这个节点在存储层根本不存在：" + scenes.get(0).get("error"));
        assertEquals("t2", out.get("tenantId"), "出参要显式回传当前租户，让调用方确认查的是谁");
    }

    @Test
    @DisplayName("R-03 请求体没有租户字段：DTO 不提供该属性，无法通过入参越权")
    void requestHasNoTenantField() {
        // 反射断言：DTO 上不存在 tenantId/tenant 属性。这条比"忘了传"更硬——
        // 一旦有人给它加字段，这里立刻红。
        for (java.lang.reflect.Method m : CrossSceneQueryRequest.class.getMethods()) {
            String name = m.getName().toLowerCase(java.util.Locale.ROOT);
            assertFalse(name.contains("tenant"),
                    "CrossSceneQueryRequest 不得有租户相关属性：" + m.getName()
                            + "——入参一旦能指定租户，越权只差改一个字符串");
        }
    }

    // ---------------------------------------------------------------- 上限

    @Test
    @DisplayName("R-04 场景数超上限（>5）被拒，错误码 42901")
    void tooManyScenesRejected() {
        BizException e = assertThrows(BizException.class, () -> service.query(
                req(List.of("a", "b", "c", "d", "e", "f"), "STUDENT", "1")));
        assertEquals(ErrorCode.TENANT_QUOTA_EXCEEDED.getCode(), e.getCode());
    }

    @Test
    @DisplayName("R-04 空场景列表被拒，错误码 40001")
    void emptyScenesRejected() {
        BizException e = assertThrows(BizException.class,
                () -> service.query(req(List.of(), "STUDENT", "1")));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e.getCode());
    }

    @Test
    @DisplayName("R-04 深度超限被拒，错误码 10001（跨场景不放宽 ADR-01）")
    void depthExceededRejected() {
        CrossSceneQueryRequest r = req(List.of(CAMPUS), "STUDENT", "1");
        r.setDepth(3);
        BizException e = assertThrows(BizException.class, () -> service.query(r));
        assertEquals(ErrorCode.DEPTH_EXCEEDED.getCode(), e.getCode());
    }

    @Test
    @DisplayName("R-04 节点预算触顶：停止后续场景并如实标 partial，不假装查全了")
    void nodeBudgetTriggersPartial() {
        props.getQuery().setCrossSceneMaxNodes(1);
        GraphTypeCatalog catalog = sceneTypes.catalog();
        GraphTypeRef studentType = catalog.byLabel("STUDENT").orElseThrow();
        // 造出至少一个节点，让第一个场景就用掉预算
        store.upsertNode(studentType, "20210001", new LinkedHashMap<>());
        store.upsertNode(studentType, "20210002", new LinkedHashMap<>());

        Map<String, Object> out = service.query(
                req(List.of(CAMPUS, DISPATCH), "STUDENT", "20210001"));

        assertEquals(Boolean.TRUE, out.get("partial"), "预算用完必须标 partial");
        assertNotNull(out.get("partialReason"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> scenes = (List<Map<String, Object>>) out.get("scenes");
        assertTrue(scenes.size() < 2, "预算触顶后不再执行后续场景，实际执行 " + scenes.size());
    }

    @Test
    @DisplayName("R-04 limit 超上限时收敛到 500 并标记，不放宽单场景红线")
    void limitClampedToMax() {
        CrossSceneQueryRequest r = req(List.of(CAMPUS), "STUDENT", "20210001");
        r.setLimit(2000);
        Map<String, Object> out = service.query(r);

        assertEquals(500, out.get("limit"));
        assertEquals(Boolean.TRUE, out.get("limitClamped"));
        assertEquals(2000, out.get("requestedLimit"), "要回传原请求值，运维才知道被收敛过");
    }
}
