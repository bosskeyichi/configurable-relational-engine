package com.campus.analytics.service;

import com.campus.analytics.client.ScreenAggregator;
import com.campus.analytics.client.ScreenAggregator.UpstreamBundle;
import com.campus.analytics.config.AnalyticsProperties;
import com.campus.analytics.dto.ScreenOverviewVO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 大屏数据口径（第十一轮 S-01 / S-03 回归防线）。
 *
 * <p>这组用例针对的是一类很具体的错误：<b>把常量当真实数据展示</b>。
 * 修复前 graphSummary 恒为 31200/156000、kpi.studentTotal 恒为 20000，
 * 图库 0 节点时大屏照样显示三万个节点。断言写在这里，是为了让"再塞个兜底常量"
 * 这种改动直接变红，而不是等到演示现场被问"这数字怎么算的"。
 */
class ScreenServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private AnalyticsProperties props;
    private ScreenAggregator aggregator;
    private SceneTerminologyService sceneTerms;
    private ScreenService service;

    @BeforeEach
    void setUp() {
        props = new AnalyticsProperties();
        // 关掉缓存：同一用例里要多次观察不同上游组合的结果
        props.setScreenCacheSeconds(0);
        aggregator = org.mockito.Mockito.mock(ScreenAggregator.class);
        sceneTerms = org.mockito.Mockito.mock(SceneTerminologyService.class);
        scene("campus");
        service = new ScreenService(aggregator, props, sceneTerms);
    }

    /** 把当前场景钉成指定值：KPI 取数口径随场景变，用例必须显式声明自己在测哪个域。 */
    private void scene(String sceneId) {
        org.mockito.Mockito.when(sceneTerms.snapshot()).thenReturn(new com.campus.common.scene.SceneSnapshot(
                sceneId, sceneId, "1.0.0", "default", false, false, null,
                java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), System.currentTimeMillis()));
    }

    private JsonNode json(String raw) {
        try {
            return mapper.readTree(raw);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void upstream(JsonNode user, JsonNode rank, JsonNode overview, JsonNode realtime) {
        upstream(user, rank, overview, realtime, null);
    }

    private void upstream(JsonNode user, JsonNode rank, JsonNode overview, JsonNode realtime,
                          JsonNode nodeCatalog) {
        org.mockito.Mockito.when(aggregator.fetchAll(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new UpstreamBundle(user, rank, overview, realtime, nodeCatalog));
    }

    @Test
    @DisplayName("graphSummary 取图库真实计数，不是 31200/156000 常量")
    void graphSummaryUsesRealCounts() {
        upstream(json("{\"total\":42}"), null,
                json("{\"nodeCount\":245,\"edgeCount\":773,\"store\":\"memory\",\"ready\":true}"), null);

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getGraphSummary()).isNotNull();
        assertThat(vo.getGraphSummary().getNodeCount()).isEqualTo(245L);
        assertThat(vo.getGraphSummary().getEdgeCount()).isEqualTo(773L);
        assertThat(vo.getGraphSummary().isReady()).isTrue();
        assertThat(vo.getGraphSummary().getStore()).isEqualTo("memory");
    }

    @Test
    @DisplayName("图库空库时如实报 0，不退化成常量")
    void emptyGraphReportsZeroNotConstant() {
        upstream(null, null,
                json("{\"nodeCount\":0,\"edgeCount\":0,\"store\":\"memory\",\"ready\":false}"), null);

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getGraphSummary().getNodeCount()).isZero();
        assertThat(vo.getGraphSummary().getEdgeCount()).isZero();
        assertThat(vo.getGraphSummary().isReady()).isFalse();
    }

    @Test
    @DisplayName("图服务不可用时 graphSummary 为 null，由前端显示占位符")
    void graphSummaryNullWhenUpstreamDown() {
        upstream(null, null, null, null);

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getGraphSummary()).isNull();
        assertThat(vo.getSources()).containsEntry("graphOverview", "fallback");
    }

    @Test
    @DisplayName("kpi 取上游真值；上游不可用时为 null 而不是 20000/8342/37/71.3")
    void kpiNullWhenUpstreamDown() {
        upstream(null, null, null, null);

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getKpi().getStudentTotal()).isNull();
        assertThat(vo.getKpi().getActiveToday()).isNull();
        assertThat(vo.getKpi().getWarningToday()).isNull();
        assertThat(vo.getKpi().getAvgPotential()).isNull();
    }

    @Test
    @DisplayName("kpi 三路都有数据时取真值，平均潜力分不编造")
    void kpiUsesUpstreamValues() {
        upstream(json("{\"total\":42}"), null, null,
                json("{\"activeStudentCount\":17,\"warningCount\":3}"));

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getKpi().getStudentTotal()).isEqualTo(42L);
        assertThat(vo.getKpi().getActiveToday()).isEqualTo(17L);
        assertThat(vo.getKpi().getWarningToday()).isEqualTo(3L);
        // 上游没有平均潜力分接口：宁可空着，也不填一个看起来合理的数
        assertThat(vo.getKpi().getAvgPotential()).isNull();
    }

    @Test
    @DisplayName("dataAsOf 只含纯时间，不混入降级中文")
    void dataAsOfIsPureTime() {
        upstream(null, null, null, null);

        ScreenOverviewVO vo = service.overview();

        String realtime = vo.getDataAsOf().get("realtime");
        assertThat(realtime).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}");
        assertThat(realtime).doesNotContain("降级");
        assertThat(vo.getDataAsOf().get("portrait")).doesNotContain("降级");
        // 降级信息改走结构化字段
        assertThat(vo.getSources()).containsEntry("realtime", "fallback");
    }

    @Test
    @DisplayName("sources 如实标注每路来源")
    void sourcesReflectUpstreamState() {
        upstream(json("{\"total\":1}"), json("[]"),
                json("{\"nodeCount\":1,\"edgeCount\":0}"), null);

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getSources()).containsEntry("user", "real")
                .containsEntry("graphOverview", "real")
                .containsEntry("graphRank", "real")
                .containsEntry("realtime", "fallback");
    }

    @Test
    @DisplayName("上游不可用时推演块返回空列表，不生成假曲线")
    void derivedBlocksEmptyWithoutUpstream() {
        upstream(null, null, null, null);

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getGrowthTrend()).isEmpty();
        assertThat(vo.getDeptDistribution()).isEmpty();
        assertThat(vo.getActivityHeatmap()).isEmpty();
        assertThat(vo.getHotCourses()).isEmpty();
        assertThat(vo.getDerivedBlocks())
                .containsExactly("growthTrend", "deptDistribution", "activityHeatmap");
    }

    @Test
    @DisplayName("学生总数为 0 时推演块全部为空，不画 0→29 的增长曲线")
    void derivedBlocksEmptyWhenTotalIsZero() {
        /* 这条用例守的是一个同屏自相矛盾：kpi.studentTotal=0，
         * 但 growthTrend 用 Math.max(1, total/600) 算出日增 1，画出 0→29；
         * deptDistribution 拆出 8 个「0 人 / 占比 16%」。总数 0 时这两块都没有信息量，
         * 而且第一条的结论（一个月涨了 29 人）与 KPI（0 人）直接冲突。 */
        upstream(json("{\"total\":0}"), null,
                json("{\"nodeCount\":0,\"edgeCount\":0,\"ready\":false}"), null);

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getKpi().getStudentTotal()).isZero();
        assertThat(vo.getGrowthTrend()).isEmpty();
        assertThat(vo.getDeptDistribution()).isEmpty();
        // 推演块声明仍然保留：空是因为没数可推，不是因为这几块改成了实测
        assertThat(vo.getDerivedBlocks())
                .containsExactly("growthTrend", "deptDistribution", "activityHeatmap");
    }

    @Test
    @DisplayName("学生总数为 1 时推演块仍要出数，别把阈值写反")
    void derivedBlocksPresentWhenTotalPositive() {
        upstream(json("{\"total\":1}"), null, null, null);

        ScreenOverviewVO vo = service.overview();

        // 1 个学生也是有效数据：曲线与分布都该有，只是数值很小
        assertThat(vo.getGrowthTrend()).hasSize(30);
        assertThat(vo.getDeptDistribution()).hasSize(8);
    }

    @Test
    @DisplayName("增长曲线末点必须等于学生总数，不能超过总数")
    void growthTrendEndsAtTotal() {
        /* 实测发现：total=2 时曲线画到 29。原因是 dailyAdd 被 Math.max(1,...) 抬到 1，
         * base 又被 max(0, 2-29) 夹到 0，于是末点 = 29。同屏 KPI 写「2」、图里画「涨到 29」，
         * 两块数据互相否定。 */
        upstream(json("{\"total\":2}"), null, null, null);

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getGrowthTrend()).hasSize(30);
        long last = vo.getGrowthTrend().get(vo.getGrowthTrend().size() - 1).getCount();
        assertThat(last).isEqualTo(2L);
        // 末点等于总数还不够：整条曲线都不能越过总数
        assertThat(vo.getGrowthTrend()).allSatisfy(p -> assertThat(p.getCount()).isLessThanOrEqualTo(2L));
    }

    @Test
    @DisplayName("院系分布各项之和必须等于学生总数")
    void deptDistributionSumsToTotal() {
        /* 逐项 Math.round(total*weight) 不守恒：total=2 时八项全是 0（合计 0 而总数 2）；
         * total=100 时可能凑成 99 或 101。分布图与 KPI 对不上账。 */
        for (long total : new long[]{2L, 7L, 100L, 1234L}) {
            props.setScreenCacheSeconds(0);
            upstream(json("{\"total\":" + total + "}"), null, null, null);

            ScreenOverviewVO vo = service.overview();
            long sum = vo.getDeptDistribution().stream()
                    .mapToLong(ScreenOverviewVO.DeptShare::getCount).sum();

            assertThat(sum).as("total=%d 时院系合计", total).isEqualTo(total);
            assertThat(vo.getDeptDistribution()).hasSize(8);
        }
    }

    @Test
    @DisplayName("分布与热力图不带校园专名，企业场景下不能显示「计算机学院」")
    void labelsAreSceneNeutral() {
        /* 实测：切到 enterprise 场景后大屏仍显示「计算机学院 16%」，
         * 而数字是按当前场景总数算的 —— 等于说「企业有 16% 的人在计算机学院」。
         * 前端标题已经按 terminology 改成「部门分布」，数据却还是学院名。
         * 真实部门名要等上游给分布接口，在那之前只能用中立序位名。 */
        upstream(json("{\"total\":100}"), null, null,
                json("{\"activeStudentCount\":60,\"warningCount\":1}"));

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getDeptDistribution()).isNotEmpty();
        assertThat(vo.getDeptDistribution())
                .allSatisfy(d -> assertThat(d.getDeptName()).doesNotContain("学院"));
        assertThat(vo.getActivityHeatmap()).isNotEmpty();
        assertThat(vo.getActivityHeatmap())
                .allSatisfy(h -> assertThat(h.getDeptName()).doesNotContain("学院"));
    }

    @Test
    @DisplayName("实时预警明细一条都不编造：上游只给数量，不给谁是谁")
    void warningsAreNeverFabricated() {
        /* 修复前按 warningCount 现造 6 条：id 9001+i、"学生"+(i+1)、等级奇偶交替、
         * 时间减 2i 小时。四个字段全假，界面却摆成可执行的现场信息。
         * 上游有数量时仍然不下发明细，明细只走 /api/realtime/warnings。 */
        upstream(null, null, null,
                json("{\"activeStudentCount\":5,\"warningCount\":6}"));

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getRealtimeWarnings()).isEmpty();
        // 数量本身是上游真值，仍然如实给出
        assertThat(vo.getKpi().getWarningToday()).isEqualTo(6L);
    }

    @Test
    @DisplayName("热力图归一化不写死 20000：那是校园量级的常量")
    void heatmapDenominatorFollowsSceneScale() {
        /* 分母写死 20000 时，一个 500 人场景的活跃率会被算成 2.5%，
         * 热力图整片压到最低档——数字没编造，但量纲属于别的场景。 */
        upstream(json("{\"total\":500}"), null, null,
                json("{\"activeStudentCount\":400,\"warningCount\":0}"));

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getActivityHeatmap()).isNotEmpty();
        // 400/500 = 0.8，落在基线上；若仍按 20000 算会是 0.02 → 被夹到 0.25 以下
        assertThat(vo.getActivityHeatmap().get(0).getValue()).isGreaterThan(0.5);
    }

    // ---------------------------------------------------------------- 场景化 KPI 口径

    @Test
    @DisplayName("校园：成员总数取学生分页，活跃与预警取 realtime")
    void campusKpiUsesStudentSources() {
        scene("campus");
        upstream(json("{\"total\":42}"), null, null,
                json("{\"activeStudentCount\":17,\"warningCount\":3}"),
                json("{\"byType\":{\"Student\":42}}"));

        ScreenOverviewVO.Kpi kpi = service.overview().getKpi();

        assertThat(kpi.getStudentTotal()).isEqualTo(42L);
        assertThat(kpi.getActiveToday()).isEqualTo(17L);
        assertThat(kpi.getWarningToday()).isEqualTo(3L);
        assertThat(service.overview().getSources()).containsEntry("activeMetric", "real");
    }

    @Test
    @DisplayName("企业：成员总数取图 Employee 计数，不读学生分页")
    void enterpriseKpiUsesEmployeeCount() {
        scene("enterprise");
        /* 学生分页同时给 42：如果实现仍读 user.total，断言会拿到 42 而不是 500。
         * 这正是要防的错误——数字是真的，口径是别的业务域的。 */
        upstream(json("{\"total\":42}"), null, null,
                json("{\"activeStudentCount\":17,\"warningCount\":3}"),
                json("{\"byType\":{\"Employee\":500,\"Department\":12}}"));

        ScreenOverviewVO.Kpi kpi = service.overview().getKpi();

        assertThat(kpi.getStudentTotal()).isEqualTo(500L);
        assertThat(service.overview().getSources()).containsEntry("nodeCatalog", "real");
    }

    @Test
    @DisplayName("医院：成员总数取图 Patient 计数")
    void hospitalKpiUsesPatientCount() {
        scene("hospital");
        upstream(json("{\"total\":42}"), null, null,
                json("{\"activeStudentCount\":17,\"warningCount\":5}"),
                json("{\"byType\":{\"Patient\":80,\"Doctor\":20}}"));

        ScreenOverviewVO.Kpi kpi = service.overview().getKpi();

        assertThat(kpi.getStudentTotal()).isEqualTo(80L);
        assertThat(kpi.getWarningToday()).isEqualTo(5L);
    }

    @Test
    @DisplayName("企业/医院：今日活跃上游没有对应指标，返回 null 并标 fallback，不拿学生活跃数冒充")
    void nonCampusActiveIsNullNotBorrowed() {
        scene("enterprise");
        upstream(json("{\"total\":42}"), null, null,
                json("{\"activeStudentCount\":17,\"warningCount\":3}"),
                json("{\"byType\":{\"Employee\":500}}"));

        ScreenOverviewVO vo = service.overview();

        // 17 是学生活跃数，冒充「活跃员工」会让读者以为企业今天有 17 人在岗
        assertThat(vo.getKpi().getActiveToday()).isNull();
        assertThat(vo.getSources()).containsEntry("activeMetric", "fallback");
        // 预警仍是真实总数：三个场景共用同一条 warning_event 统计
        assertThat(vo.getKpi().getWarningToday()).isEqualTo(3L);
    }

    @Test
    @DisplayName("节点目录不可用：企业成员总数为 null，不用 0 或学生数兜底")
    void missingNodeCatalogLeavesTotalNull() {
        scene("enterprise");
        upstream(json("{\"total\":42}"), null, null, null, null);

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getKpi().getStudentTotal()).isNull();
        assertThat(vo.getSources()).containsEntry("nodeCatalog", "fallback");
    }

    @Test
    @DisplayName("节点快照被截断：计数不可信，返回 null 并标 fallback，不拿偏小数当总数")
    void truncatedCatalogIsNotTrusted() {
        scene("enterprise");
        /* max-nodes 截断后 byType 只是前 5000 个节点的分布。
         * 若照常返回，大屏会写「员工 5000 人」而实际可能有两万——
         * 数字看起来正常，没有任何迹象提示它是截断值。 */
        upstream(json("{\"total\":42}"), null, null, null,
                json("{\"byType\":{\"Employee\":5000},\"nodeCount\":5000,\"snapshotTruncated\":true}"));

        ScreenOverviewVO vo = service.overview();

        assertThat(vo.getKpi().getStudentTotal()).isNull();
        assertThat(vo.getSources()).containsEntry("nodeCatalog", "fallback");
    }

    @Test
    @DisplayName("场景配置取不到时按 campus 口径出数，不切到不存在的场景")
    void sceneFailureFallsBackToCampus() {
        org.mockito.Mockito.when(sceneTerms.snapshot())
                .thenThrow(new IllegalStateException("图服务不可用"));
        upstream(json("{\"total\":42}"), null, null,
                json("{\"activeStudentCount\":17,\"warningCount\":3}"),
                json("{\"byType\":{\"Student\":42}}"));

        ScreenOverviewVO vo = service.overview();

        // 场景取不到时按 campus 口径：学生总数与学生活跃数都还能出数
        assertThat(vo.getKpi().getStudentTotal()).isEqualTo(42L);
        assertThat(vo.getKpi().getActiveToday()).isEqualTo(17L);
        assertThat(vo.getSources()).containsEntry("activeMetric", "real");
    }

    @Test
    @DisplayName("字段名固定：KPI 仍是 studentTotal/activeToday/warningToday，换场景不改名")
    void kpiFieldNamesStayStableAcrossScenes() throws Exception {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (java.lang.reflect.Method m : ScreenOverviewVO.Kpi.class.getDeclaredMethods()) {
            if (m.getName().startsWith("get") && m.getParameterCount() == 0) {
                names.add(m.getName().substring(3));
            }
        }
        // 前端按这三个名字读；改名会让界面标签与数据脱节
        assertThat(names).contains("StudentTotal", "ActiveToday", "WarningToday");
    }

    @Test
    @DisplayName("热门课程用真实 PageRank，上游缺失时不塞编造课程名")
    void hotCoursesOnlyFromUpstream() {
        upstream(null, null, null, null);
        assertThat(service.overview().getHotCourses()).isEmpty();

        props.setScreenCacheSeconds(0);
        upstream(null,
                json("[{\"courseName\":\"机器学习\",\"pagerank\":0.0182,\"studentCount\":1203}]"),
                null, null);
        List<ScreenOverviewVO.HotCourse> courses = service.overview().getHotCourses();
        assertThat(courses).hasSize(1);
        assertThat(courses.get(0).getCourseName()).isEqualTo("机器学习");
    }
}
