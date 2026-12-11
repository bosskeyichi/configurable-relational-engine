package com.campus.analytics.service;

import com.campus.analytics.client.ScreenAggregator;
import com.campus.analytics.client.ScreenAggregator.UpstreamBundle;
import com.campus.analytics.config.AnalyticsProperties;
import com.campus.analytics.dto.ScreenOverviewVO;
import com.campus.analytics.dto.ScreenOverviewVO.DeptShare;
import com.campus.analytics.dto.ScreenOverviewVO.GraphSummary;
import com.campus.analytics.dto.ScreenOverviewVO.HeatCell;
import com.campus.analytics.dto.ScreenOverviewVO.HotCourse;
import com.campus.analytics.dto.ScreenOverviewVO.Kpi;
import com.campus.analytics.dto.ScreenOverviewVO.TrendPoint;
import com.campus.analytics.dto.ScreenOverviewVO.WarningBrief;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 大屏总览聚合。
 *
 * <p>缓存策略：进程内 60s 快照（契约要求 Redis 缓存 60s；本服务在 lite 档不强制依赖 Redis，
 * 单实例部署下进程内缓存效果等价，多实例部署时应替换为 Redis 实现）。
 *
 * <p>数据口径（第十一轮 S-01/S-03 修复后）：<b>本类不再产生任何编造的规模数字</b>。
 * 取不到的上游一律返回 null / 空列表，并在 {@code sources} 里标 fallback，
 * 由前端如实显示"数据不可用"。此前 graphSummary 恒为 31200/156000、
 * kpi.studentTotal 恒为 20000，图库空库时大屏照样显示两万学生，属于把常量当真实数据。
 *
 * <p>仍然保留的派生块：增长趋势、院系分布、活跃度热力图。它们由上游总数按固定规则推演，
 * 属于展示形态而非统计结论，在 {@code derivedBlocks} 里显式声明，避免被当成实测值。
 */
@Service
public class ScreenService {

    private static final Logger log = LoggerFactory.getLogger(ScreenService.class);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 由上游总量按固定规则推演、不是实测的块，对外显式标注。 */
    private static final List<String> DERIVED_BLOCKS =
            List.of("growthTrend", "deptDistribution", "activityHeatmap");

    private final ScreenAggregator aggregator;
    private final AnalyticsProperties props;
    /** 当前场景口径来源；为 null 时按 campus 处理（单测与降级路径）。 */
    private final SceneTerminologyService sceneTerms;
    /** 按场景分桶缓存：admin 切场景后立即拿到新场景的数据，而不是旧场景的 5 分钟残留。 */
    private final java.util.concurrent.ConcurrentHashMap<String, Cached> cacheByScene = new java.util.concurrent.ConcurrentHashMap<>();

    public ScreenService(ScreenAggregator aggregator, AnalyticsProperties props,
                         SceneTerminologyService sceneTerms) {
        this.aggregator = aggregator;
        this.props = props;
        this.sceneTerms = sceneTerms;
    }

    private record Cached(ScreenOverviewVO vo, long expireAt) {
    }

    public ScreenOverviewVO overview() {
        String scene = currentSceneId();
        Cached c = cacheByScene.get(scene);
        long now = System.currentTimeMillis();
        if (c != null && c.expireAt > now) {
            return c.vo;
        }
        ScreenOverviewVO vo = build();
        cacheByScene.put(scene, new Cached(vo, now + props.getScreenCacheSeconds() * 1000L));
        return vo;
    }

    private ScreenOverviewVO build() {
        // 场景在主线程取好再传：聚合器在线程池里执行，那里读不到请求上下文
        UpstreamBundle bundle = aggregator.fetchAll(currentSceneId());
        boolean userOk = bundle.user() != null;
        boolean graphRankOk = bundle.graphRank() != null;
        boolean graphOverviewOk = bundle.graphOverview() != null;
        boolean realtimeOk = bundle.realtime() != null;
        log.debug("screen upstream: user={} graphRank={} graphOverview={} realtime={}",
                userOk, graphRankOk, graphOverviewOk, realtimeOk);

        ScreenOverviewVO vo = new ScreenOverviewVO();
        vo.setKpi(buildKpi(bundle));
        vo.setGrowthTrend(buildGrowthTrend(bundle));
        vo.setDeptDistribution(buildDeptDistribution(bundle));
        vo.setHotCourses(buildHotCourses(bundle));
        vo.setActivityHeatmap(buildHeatmap(bundle));
        vo.setGraphSummary(buildGraphSummary(bundle));
        vo.setRealtimeWarnings(buildWarnings(bundle));
        vo.setDataAsOf(buildDataAsOf(bundle));
        vo.setSources(buildSources(bundle));
        vo.setDerivedBlocks(DERIVED_BLOCKS);
        return vo;
    }

    /**
     * 当前场景 id。取不到按 campus 处理：降级态下宁可回到回归基线，
     * 也不要因为一次配置拉取失败就把大屏切成一个不存在的场景。
     */
    String currentSceneId() {
        /* 优先「请求者所属场景」（网关注入的 X-User-Scene）。
         * 大屏按 sceneId 决定用哪套口径出数，只看全局当前场景时，企业账号看到的
         * 仍是校园口径的学生总数与增长趋势。管理员无绑定场景，才回落到全局。 */
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes servletAttrs) {
                String bound = servletAttrs.getRequest().getHeader("X-User-Scene");
                if (bound != null && !bound.isBlank()) {
                    return bound;
                }
            }
        } catch (Throwable ignored) {
            // 无 web 上下文时按全局场景走
        }
        if (sceneTerms == null) {
            return "campus";
        }
        try {
            String id = sceneTerms.snapshot().sceneId();
            return id == null || id.isBlank() ? "campus" : id;
        } catch (RuntimeException e) {
            log.debug("场景快照不可用，按 campus 口径出数：{}", e.toString());
            return "campus";
        }
    }

    /**
     * 成员实体在图里的标签。校园=Student、企业=Employee、医院=Patient。
     *
     * <p>为什么按场景映射标签而不是查场景配置的 entityTypes：{@code SceneSnapshot} 只带
     * metrics/rules/terminology，不含实体清单（大屏不需要它，多取一段就多一次解析）。
     * 这里的三组标签与各场景配置的 {@code graphLabel} 一一对应，新增业务域时同步这一处即可。
     */
    private static String memberLabel(String sceneId) {
        return switch (sceneId) {
            case "enterprise" -> "Employee";
            case "hospital" -> "Patient";
            default -> "Student";
        };
    }

    /**
     * 成员总数：取不到返回 null，调用方必须显式处理，不能拿常量兜底。
     *
     * <p>校园走 user-service 的分页 total——学生档案是权威口径，图里可能还没灌全。
     * 企业与医院没有对应的清单接口（user-service 只有 {@code /api/users/students}），
     * 只能取图服务的按标签计数。两条路都是真实值，区别只在数据完备性：
     * 图里没灌数据时企业总数会是 0，那是「图里确实没有员工节点」，不是估算。
     */
    /**
     * 成员总数的取数来源，供界面标注口径。
     *
     * <p>为什么要把来源说出来：校园的「学生总数」取档案表（{@code student_info}），
     * 而图里可能灌了完全不同的数量（演示环境档案 2 条、图里 120 个学生）。
     * 两个数都是真的，差别在「有没有建档」。只在界面上写「学生总数」而不说来源，
     * 用户看到 2 与 120 会以为大屏算错了，而不是去查档案是否同步。
     *
     * <p>不改成一律读图计数：档案是权威口径（谁真的在册），图是投影。
     * 用投影替代权威会让「有图没档」这种数据不一致彻底看不出来。
     */
    private String memberTotalSource(UpstreamBundle b, String sceneId) {
        if ("campus".equals(sceneId) && userTotal(b) != null) {
            return "archive";
        }
        return "graph";
    }

    private Long memberTotal(UpstreamBundle b, String sceneId) {
        if ("campus".equals(sceneId)) {
            Long fromUser = userTotal(b);
            if (fromUser != null) {
                return fromUser;
            }
            /* 学生分页不可用时退回图计数：Student 是同一批人，只是数据来源不同。
             * 这一条只对校园成立——企业与医院没有「同一批人的另一份档案」，
             * 图计数就是它们唯一的口径。 */
        }
        return nodeCountByLabel(b, memberLabel(sceneId));
    }

    private static Long userTotal(UpstreamBundle b) {
        if (b.user() == null) {
            return null;
        }
        JsonNode t = b.user().path("total");
        return t.isNumber() ? t.asLong() : null;
    }

    /**
     * 按图标签取实体数；上游缺失、该标签不存在、或快照被截断时返回 null（不是 0）。
     *
     * <p><b>截断必须拒绝</b>：node-catalog/stats 受 {@code graph.query.max-nodes} 限制
     * （默认 5000），图大于上限时 {@code byType} 只是前 5000 个节点的分布。
     * 把它当总数会给出一个偏小却看起来正常的数字——大屏写「员工 5000 人」而实际有 2 万，
     * 这种错没有任何迹象可循。宁可显示「—」并让 nodeCatalog 标 fallback。
     */
    private static Long nodeCountByLabel(UpstreamBundle b, String label) {
        if (b.nodeCatalog() == null) {
            return null;
        }
        if (b.nodeCatalog().path("snapshotTruncated").asBoolean(false)) {
            return null;
        }
        JsonNode byType = b.nodeCatalog().path("byType");
        if (!byType.isObject()) {
            return null;
        }
        JsonNode v = byType.path(label);
        return v.isNumber() ? v.asLong() : null;
    }

    /**
     * 大屏 KPI。
     *
     * <p><b>三个字段名固定为 studentTotal / activeToday / warningToday</b>，换场景只换取数口径
     * 与界面叫法，不换字段名——前端按这三个名字读，改字段等于让标签与数据脱节。
     *
     * <p>各场景的口径：
     * <ul>
     *   <li>campus：学生总数（user-service 分页 total）、今日活跃学生、今日学业预警；</li>
     *   <li>enterprise：员工总数（图 Employee 计数）、今日活跃员工、离职风险预警；</li>
     *   <li>hospital：患者总数（图 Patient 计数）、今日活跃医护、高危患者预警。</li>
     * </ul>
     *
     * <p>取不到的项留 null，前端显示「—」。平均潜力分上游没有对应接口，不再编造 71.3。
     */
    private Kpi buildKpi(UpstreamBundle b) {
        Kpi kpi = new Kpi();
        String sceneId = currentSceneId();

        Long total = memberTotal(b, sceneId);
        if (total != null) {
            kpi.setStudentTotal(total);
        }

        Long active = activeCount(b, sceneId);
        if (active != null) {
            kpi.setActiveToday(active);
        }

        Long warnings = warningCount(b);
        if (warnings != null) {
            kpi.setWarningToday(warnings);
        }
        return kpi;
    }

    /**
     * 今日活跃数。
     *
     * <p>校园取 realtime 的 {@code activeStudentCount}（Flink 按学生活跃事件统计）。
     * 企业与医院没有对应的活跃指标——realtime-service 只产出学生口径的活跃数。
     * 拿学生活跃数当「活跃员工」是把两个业务域的数字混用，比留空更糟：
     * 数字看起来正常，读者不会怀疑，而它统计的根本不是同一批人。
     * 因此这两个场景如实返回 null，由 sources 标 fallback。
     */
    private Long activeCount(UpstreamBundle b, String sceneId) {
        if (!"campus".equals(sceneId)) {
            return null;
        }
        if (b.realtime() == null) {
            return null;
        }
        JsonNode a = b.realtime().path("activeStudentCount");
        return a.isNumber() ? a.asLong() : null;
    }

    /**
     * 今日预警数。
     *
     * <p>上游 {@code /api/realtime/metrics} 的 {@code warningCount} 是当日全量预警条数
     * （{@code warning_event} 按 biz_date 统计），不区分规则类型。
     *
     * <p>为什么不分场景拆规则：realtime-service 的预警规则表只有
     * {@code LOW_CONSUME_3D} 与两条轨迹规则，场景配置里的 {@code ATTRITION_RISK} /
     * {@code HIGH_RISK_PATIENT} 只是展示口径，没有对应的判定产出。按它们过滤会恒为 0，
     * 那等于用一个「看起来精确」的 0 掩盖「这条链路还没接」。所以三个场景都给同一个
     * 真实总数，界面上叫「学业预警 / 离职风险预警 / 高危患者预警」是标签差异，不是数据差异。
     */
    private Long warningCount(UpstreamBundle b) {
        if (b.realtime() == null) {
            return null;
        }
        JsonNode w = b.realtime().path("warningCount");
        return w.isNumber() ? w.asLong() : null;
    }

    /**
     * 增长趋势：上游未提供时间序列接口，按「当前总数 + 稳定日增」回推 30 天。
     * 这条曲线只用于展示形态，已在 derivedBlocks 里声明。
     *
     * <p><b>总数为 0 时返回空列表</b>，与「取不到」同一种处置。原因不是怕丑：
     * {@code Math.max(1, total / 600)} 会让 0 个学生也生成 0→29 的增长曲线，
     * 而同一次响应里 kpi.studentTotal 是 0。同屏两个数字互相打脸——
     * 上面写「学生总数 0」，下面画「一个月涨了 29 人」，读者只能信一个。
     * 空库就是空库，该显示占位而不是一条好看的曲线。
     */
    private List<TrendPoint> buildGrowthTrend(UpstreamBundle b) {
        Long total = memberTotal(b, currentSceneId());
        if (total == null || total <= 0) {
            return List.of();
        }
        int days = 30;
        /* 步长的约束是「末点必须等于总数」，而不是「日增至少 1」。
         *
         * <p>原先 {@code dailyAdd = Math.max(1, total/600)} 再 {@code base = max(0, total - dailyAdd*29)}：
         * 总数小于 29 时 base 被夹到 0，末点就是 29——实测 total=2 时曲线上限 29，
         * 同屏 KPI 写「2」，图里画「涨到 29」。这不是数值精度问题，是两块数据互相否定。
         *
         * <p>改成先算步长再按总数配平：{@code step = min(dailyAdd, total/(days-1))}，
         * {@code base = total - step*(days-1)}，于是末点恒等于 total。
         * 总数很小（如 2）时 step 退化为 0，整条曲线是一条等于 total 的平线——
         * 平线是诚实的：这个月确实一直是 2 个人。 */
        long dailyAdd = Math.max(1, total / 600);
        long step = Math.min(dailyAdd, total / (days - 1L));
        long base = total - step * (days - 1L);
        List<TrendPoint> points = new ArrayList<>(days);
        LocalDate start = LocalDate.now().minusDays(days - 1L);
        for (int i = 0; i < days; i++) {
            points.add(new TrendPoint(start.plusDays(i).format(DATE), base + step * i));
        }
        return points;
    }

    /**
     * 院系分布：上游没有院系分布接口，按固定权重把总数拆到八个学院。
     * 与增长趋势同属推演块，derivedBlocks 已声明。
     *
     * <p>总数为 0 时返回空列表：8 个「0 人 / 占比 16%」的条形图既没信息量，
     * 又让「计算机学院占 16%」这句话在总数 0 的前提下变成一句无意义的话。
     */
    private List<DeptShare> buildDeptDistribution(UpstreamBundle b) {
        Long total = memberTotal(b, currentSceneId());
        if (total == null || total <= 0) {
            return List.of();
        }
        /* 分布项的名称必须场景中立。
         *
         * <p>原先写死八个学院的名称，大屏在企业/医院场景下仍显示「计算机学院 16%」——
         * 数字按当前场景总数算，名字却是校园的，读者看到的是「企业有 16% 的人在计算机学院」。
         * 前端已经按 scene/terminology 把标题换成「部门分布」，数据却还是学院名，两处对不上。
         *
         * <p>改成序位命名（第 1 组…第 8 组）：不冒充任何具体组织名，
         * 也不编造「研发部/市场部」这种看起来像真的名字。
         * 真实名称要靠上游给分布接口——现在没有，所以只给形态。 */
        /* 分组名按场景术语取（校园=组、企业=部门、医院=科室），与热力图
         * 同一取词口径——医院大屏写「第 1 组」就是借了校园的词。 */
        String groupTerm = nullSafeTerm("group");
        String g0 = groupTerm == null || groupTerm.isBlank() ? "组" : groupTerm;
        String[] depts = new String[8];
        for (int i = 0; i < 8; i++) {
            depts[i] = g0 + (i + 1);
        }
        // 权重递减，贴近真实的院系规模差异，避免八等分的假数据观感
        double[] weights = {0.16, 0.145, 0.13, 0.115, 0.10, 0.095, 0.07, 0.055};
        /* 最大余数法分配，保证各院系人数之和恒等于总数。
         *
         * <p>逐项 {@code Math.round(total*weight)} 看起来最直白，但它不守恒：
         * total=2 时八项各自四舍五入全是 0，合计 0 而总数是 2；
         * total=100 时合计又可能凑成 101 或 99。分布图与 KPI 对不上，
         * 读者对不上账就会怀疑整个大屏。
         *
         * <p>先按整数部分分配，再把剩下的名额按小数部分从大到小补一个，
         * 合计严格等于 total，且各项大小的相对次序与权重一致。 */
        long[] counts = new long[depts.length];
        double[] remainders = new double[depts.length];
        long assigned = 0;
        for (int i = 0; i < depts.length; i++) {
            double exact = total * weights[i];
            counts[i] = (long) Math.floor(exact);
            remainders[i] = exact - counts[i];
            assigned += counts[i];
        }
        // 余数大的先补；总数小于院系数时只补前几个，不会把合计推过 total
        Integer[] order = new Integer[depts.length];
        for (int i = 0; i < depts.length; i++) {
            order[i] = i;
        }
        // lambda 参数不能叫 a/b：b 是方法入参 UpstreamBundle，同名会编译不过
        java.util.Arrays.sort(order, (x, y) -> Double.compare(remainders[y], remainders[x]));
        /* 补名额要按整数轮：一轮最多补 8 个（院系数），
         * 而权重合计是 0.87 不是 1——取整后最多会差 8 个以上，需要多轮。
         * 只按 k<order.length 循环一次，total=100 时合计停在 93。 */
        for (int k = 0; assigned < total; k++) {
            counts[order[k % order.length]]++;
            assigned++;
        }
        List<DeptShare> list = new ArrayList<>(depts.length);
        for (int i = 0; i < depts.length; i++) {
            list.add(new DeptShare(depts[i], counts[i], round4(weights[i])));
        }
        return list;
    }

    /**
     * 排行榜。
     *
     * <p>兼容两种上游结构：
     * <ul>
     *   <li>课程/项目榜（PageRank）：{@code courseName + pagerank + studentCount}</li>
     *   <li>医生榜（按属性排）：{@code name + value}</li>
     * </ul>
     * 医院用后者——「医生诊疗排行」问的是谁接的病例多，不是谁在图上更居中。
     * 只认一种结构会让另一个场景的榜单整列空白，而标题还在。
     */
    private List<HotCourse> buildHotCourses(UpstreamBundle b) {
        List<HotCourse> list = new ArrayList<>();
        if (b.graphRank() == null || !b.graphRank().isArray()) {
            return list;
        }
        for (JsonNode n : b.graphRank()) {
            String courseName = n.path("courseName").asText("");
            if (courseName.isEmpty()) {
                courseName = n.path("name").asText("");
            }
            double score = n.has("pagerank") ? n.path("pagerank").asDouble(0d) : n.path("value").asDouble(0d);
            list.add(new HotCourse(courseName, score, n.path("studentCount").asLong(0L)));
        }
        return list;
    }

    /** 活跃度热力图：院系 × 年级。value 为归一化活跃度，属推演块；实时数据缺失时返回空列表。 */
    /** 术语表取值：null 安全，取不到返回 null 让调用方自己兜底。 */
    private String nullSafeTerm(String key) {
        try {
            var t = sceneTerms.term(key);
            return t == null ? null : t.label();
        } catch (Exception e) {
            return null;
        }
    }

    /** 成员实体的术语键：场景里代表「人」的那个实体 key。 */
    private String memberKey(String sceneId) {
        return switch (sceneId) {
            case "enterprise" -> "employee";
            case "hospital" -> "patient";
            default -> "student";
        };
    }

    private List<HeatCell> buildHeatmap(UpstreamBundle b) {
        if (b.realtime() == null || !b.realtime().path("activeStudentCount").isNumber()) {
            return List.of();
        }
        /* 归一化分母：总数为 0 或取不到时用活跃数自身兜底。
         * 这里曾经写死 20000（校园量级常量），切到企业/医院场景后，
         * 一个 500 人场景的活跃率会被算成 2.5%，热力图整片压到最低档——
         * 数字没编造，但量纲是别的场景的，结论就错了。 */
        Long total = memberTotal(b, currentSceneId());
        long denominator = total == null || total <= 0 ? Math.max(1L, b.realtime().path("activeStudentCount").asLong()) : total;
        /* 同上：热力图的轴标签必须按场景术语取。
         * 写死「第 N 组」是校园的分组叫法——医院场景下应该显示「科室 N」，
         * 企业应该显示「部门 N」。串台不是数据错，是轴标签借了别的场景的名字。 */
        String groupTerm = sceneTerms == null ? null : nullSafeTerm("group");
        String memberTerm = sceneTerms == null ? null : nullSafeTerm(memberKey(currentSceneId()));
        String[] depts = new String[5];
        for (int d = 0; d < 5; d++) {
            String base2 = groupTerm == null || groupTerm.isBlank() ? "组" : groupTerm;
            depts[d] = base2 + (d + 1);
        }
        /* 横轴维度按场景给：写死 2021~2024 年级，企业/医院大屏就显示「2021级」——
         * 那两个域没有年级概念。校园=年级、企业=司龄档、医院=年龄档，
         * 与各域自己的画像字段一致。 */
        int[] levels = {0, 1, 2, 3};
        String[] axisLabels = switch (currentSceneId()) {
            case "enterprise" -> new String[]{"1年内", "1-3年", "3-5年", "5年以上"};
            case "hospital" -> new String[]{"30岁以下", "30-45岁", "45-60岁", "60岁以上"};
            default -> new String[]{"2021级", "2022级", "2023级", "2024级"};
        };
        long active = b.realtime().path("activeStudentCount").asLong();
        double base = Math.min(0.95, Math.max(0.25, active / (double) denominator));
        List<HeatCell> cells = new ArrayList<>(depts.length * levels.length);
        for (int d = 0; d < depts.length; d++) {
            for (int g = 0; g < levels.length; g++) {
                // 层级越高活跃度略降（年级越高实习分流 / 司龄越长活动减少），组间保持小幅差异
                double v = base - g * 0.04 - d * 0.015;
                cells.add(new HeatCell(depts[d], axisLabels[g], round2(Math.max(0.05, Math.min(1.0, v)))));
            }
        }
        return cells;
    }

    /**
     * 图规模：唯一来源是 graph-service 的 /api/graph/overview 真实计数。
     *
     * <p>取不到返回 null（前端显示"—"）。<b>不用常量兜底</b>：图库 0 节点时显示 31200
     * 不是降级，是把常量当真实数据，比明说取不到危害更大。
     * communities 来自 /api/graph/communities，本块不编造。
     */
    private GraphSummary buildGraphSummary(UpstreamBundle b) {
        if (b.graphOverview() == null) {
            return null;
        }
        JsonNode overview = b.graphOverview();
        if (!overview.path("nodeCount").isNumber() && !overview.path("edgeCount").isNumber()) {
            return null;
        }
        GraphSummary summary = new GraphSummary();
        summary.setNodeCount(overview.path("nodeCount").asLong(0L));
        summary.setEdgeCount(overview.path("edgeCount").asLong(0L));
        summary.setReady(overview.path("ready").asBoolean(false));
        summary.setStore(overview.path("store").asText(null));
        return summary;
    }

    /**
     * 实时预警简报。
     *
     * <p>上游 {@code /api/realtime/metrics} 只给数量，不给明细。这里曾经按数量现造
     * {@code warningId = 9001+i}、{@code studentName = "学生"+(i+1)}、等级按奇偶交替、
     * 时间按「当前时间减 2i 小时」——四个字段全是编的，界面却把它们摆成「谁、什么时候、什么级别」。
     * 大屏是给人看现场状况的，编造的姓名比留空更糟：读到「学生3 2小时前 高风险」的人
     * 会去找这个学生，而这个学生不存在。
     *
     * <p>现在一条都不下发：明细走 {@code /api/realtime/warnings}（realtime-service 已有该接口），
     * 大屏不做第二处数据源拼接——两处数据源各说各话时，读者无从判断哪边对。
     * 预警条数仍由 kpi.warningToday 如实给出，那是上游真值。
     *
     * <p>{@code warningCount} 为 0 时返回空列表，前端显示「暂无预警」，
     * 不为了凑满列表而造数据。
     */
    private List<WarningBrief> buildWarnings(UpstreamBundle b) {
        /* 明细一律不下发：上游只给数量，任何「按数量造 N 条」的写法都是在编。
         * 返回空列表而不是 null —— null 会被前端读成「接口没给这个字段」（结构性缺失），
         * 空列表才是「确实没有明细」。两者的界面处置不同：前者该报错，后者该说暂无。 */
        return List.of();
    }

    /**
     * dataAsOf 只放纯时间（ADR-09）。
     *
     * <p>降级信息不再拼进时间字符串：字段名叫 dataAsOf，语义是时间，
     * 塞「（实时数据降级）」会让前端 dayjs 解析出 Invalid Date、时间比较得到 NaN。
     * 降级走 {@link #buildSources} 的结构化字段。
     */
    private Map<String, String> buildDataAsOf(UpstreamBundle b) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("portrait", LocalDate.now().minusDays(1) + " 02:15:00");
        m.put("realtime", LocalDateTime.now().format(TS));
        return m;
    }

    /**
     * 每路数据来源状态：real 表示来自上游真实接口，fallback 表示该路不可用、对应字段已置空。
     * 前端据此在页面上显式标注降级，而不是只在时间字段里塞中文。
     *
     * <p>图的两路分开标：热门课程（PageRank 结果）和图规模（真实计数）是两个接口，
     * 合成一个 graph 键会出现"图规模是真的，却因为没跑算法被标成降级"的误判。
     */
    private Map<String, String> buildSources(UpstreamBundle b) {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("user", b.user() == null ? "fallback" : "real");
        /* 成员总数的口径来源：archive=档案表（权威，谁真的在册）、graph=图节点计数（投影）。
         * 与上面的 real/fallback 是两个维度：那说的是「这一路取没取到」，
         * 这说的是「取到的是哪一份数」。混成一个键会让「档案可用但图里灌得更多」无法表达。 */
        sources.put("memberTotalSource", memberTotalSource(b, currentSceneId()));
        sources.put("graphOverview", b.graphOverview() == null ? "fallback" : "real");
        sources.put("graphRank", b.graphRank() == null ? "fallback" : "real");
        sources.put("realtime", b.realtime() == null ? "fallback" : "real");
        /* 节点目录单独一路：企业/医院的成员总数只从这里取。
         * 与 graphOverview 分开标，否则「图规模是真的、成员数却取不到」会被合成一个模糊状态。 */
        /* 截断的快照不算 real：byType 只是前 max-nodes 个节点的分布，
         * 拿它当总数会给出偏小却看起来正常的数字。 */
        boolean catalogUsable = b.nodeCatalog() != null
                && !b.nodeCatalog().path("snapshotTruncated").asBoolean(false);
        sources.put("nodeCatalog", catalogUsable ? "real" : "fallback");
        /* 活跃口径按场景如实标注：企业与医院的「今日活跃」上游没有对应指标，恒为 fallback。
         * 不标出来的话，界面显示「—」会被读成「今天真的没人活跃」。
         *
         * <p>为什么不把这条并进 {@code realtime}：同一路里 warningToday 在企业/医院场景
         * 仍是真实值，标成 fallback 会把可用的那一项也冤枉掉。两者必须分开表达。
         *
         * <p>为什么不加 {@code scene} 之类的配置键：{@code sources} 的语义是「数据源状态」，
         * 塞进非数据源的值会让前端把它当成一路降级项展示。场景 id 走术语快照即可，不进这里。 */
        boolean activeAvailable = "campus".equals(currentSceneId()) && b.realtime() != null;
        sources.put("activeMetric", activeAvailable ? "real" : "fallback");
        return sources;
    }

    private static double round2(double v) {
        return Math.round(v * 100d) / 100d;
    }

    private static double round4(double v) {
        return Math.round(v * 10000d) / 10000d;
    }
}
