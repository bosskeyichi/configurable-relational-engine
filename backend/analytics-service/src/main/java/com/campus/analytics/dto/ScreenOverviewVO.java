package com.campus.analytics.dto;

import java.util.List;
import java.util.Map;

/**
 * 大屏总览出参（docs/API契约.md §9.1）。
 * 一次拉全屏，避免前端并发十几个请求把网关打满。
 * dataAsOf 分项标注：画像类为 T+1 批处理结果，实时类为 Flink 产出（ADR-09）。
 */
public class ScreenOverviewVO {

    private Kpi kpi;
    private List<TrendPoint> growthTrend;
    private List<DeptShare> deptDistribution;
    private List<HotCourse> hotCourses;
    private List<HeatCell> activityHeatmap;
    private GraphSummary graphSummary;
    private List<WarningBrief> realtimeWarnings;
    private Map<String, String> dataAsOf;

    /**
     * 每路数据来源状态（real / fallback）。降级信息走这个结构化字段，
     * 不拼进 dataAsOf —— 后者语义是时间，混入文案会让前端时间解析失败。
     */
    private Map<String, String> sources;

    /** 由上游总量按固定规则推演、不是实测的块名，前端据此标注"推算值"。 */
    private List<String> derivedBlocks;

    /**
     * 大屏 KPI。四个指标都是包装类型：上游取不到时留 null 由前端显示"—"，
     * 不能用 0 或常量冒充——0 会被读成"真的一个学生都没有"。
     * avgPotential 上游暂无对应接口，恒为 null，不再编造固定值。
     */
    public static class Kpi {
        private Long studentTotal;
        private Long activeToday;
        private Long warningToday;
        private Double avgPotential;

        public Kpi() {
        }

        public Kpi(Long studentTotal, Long activeToday, Long warningToday, Double avgPotential) {
            this.studentTotal = studentTotal;
            this.activeToday = activeToday;
            this.warningToday = warningToday;
            this.avgPotential = avgPotential;
        }

        public Long getStudentTotal() {
            return studentTotal;
        }

        public void setStudentTotal(Long studentTotal) {
            this.studentTotal = studentTotal;
        }

        public Long getActiveToday() {
            return activeToday;
        }

        public void setActiveToday(Long activeToday) {
            this.activeToday = activeToday;
        }

        public Long getWarningToday() {
            return warningToday;
        }

        public void setWarningToday(Long warningToday) {
            this.warningToday = warningToday;
        }

        public Double getAvgPotential() {
            return avgPotential;
        }

        public void setAvgPotential(Double avgPotential) {
            this.avgPotential = avgPotential;
        }
    }

    /** 增长趋势单点：date 为 yyyy-MM-dd。 */
    public static class TrendPoint {
        private String date;
        private long count;

        public TrendPoint() {
        }

        public TrendPoint(String date, long count) {
            this.date = date;
            this.count = count;
        }

        public String getDate() {
            return date;
        }

        public void setDate(String date) {
            this.date = date;
        }

        public long getCount() {
            return count;
        }

        public void setCount(long count) {
            this.count = count;
        }
    }

    /** 院系分布：ratio 为该院系占全校比例，保留 4 位小数。 */
    public static class DeptShare {
        private String deptName;
        private long count;
        private double ratio;

        public DeptShare() {
        }

        public DeptShare(String deptName, long count, double ratio) {
            this.deptName = deptName;
            this.count = count;
            this.ratio = ratio;
        }

        public String getDeptName() {
            return deptName;
        }

        public void setDeptName(String deptName) {
            this.deptName = deptName;
        }

        public long getCount() {
            return count;
        }

        public void setCount(long count) {
            this.count = count;
        }

        public double getRatio() {
            return ratio;
        }

        public void setRatio(double ratio) {
            this.ratio = ratio;
        }
    }

    /** 热门课程：pagerank 来自 graph-service 的 GraphX 结果，不在此服务内计算。 */
    public static class HotCourse {
        private String courseName;
        private double pagerank;
        private long studentCount;

        public HotCourse() {
        }

        public HotCourse(String courseName, double pagerank, long studentCount) {
            this.courseName = courseName;
            this.pagerank = pagerank;
            this.studentCount = studentCount;
        }

        public String getCourseName() {
            return courseName;
        }

        public void setCourseName(String courseName) {
            this.courseName = courseName;
        }

        public double getPagerank() {
            return pagerank;
        }

        public void setPagerank(double pagerank) {
            this.pagerank = pagerank;
        }

        public long getStudentCount() {
            return studentCount;
        }

        public void setStudentCount(long studentCount) {
            this.studentCount = studentCount;
        }
    }

    /** 热力格：院系 × 年级，value 为归一化活跃度 [0,1]。 */
    public static class HeatCell {
        private String deptName;
        /**
         * 纵轴分组维度（原为年级 int）。
         *
         * <p>写死 2021~2024 年级会让企业/医院大屏的横轴显示「2021级」——
         * 那两个域没有年级概念。改为字符串后按场景给：
         * 校园=年级、企业=司龄档、医院=年龄档。
         */
        private String grade;
        private double value;

        public HeatCell() {
        }

        public HeatCell(String deptName, String grade, double value) {
            this.deptName = deptName;
            this.grade = grade;
            this.value = value;
        }

        public String getDeptName() {
            return deptName;
        }

        public void setDeptName(String deptName) {
            this.deptName = deptName;
        }

        public String getGrade() {
            return grade;
        }

        public void setGrade(String grade) {
            this.grade = grade;
        }

        public double getValue() {
            return value;
        }

        public void setValue(double value) {
            this.value = value;
        }
    }

    /**
     * 图规模：nodeCount/edgeCount 来自 graph-service /api/graph/overview 的真实计数。
     * 图服务不可用时整个 graphSummary 为 null，前端显示"—"，不再用常量兜底。
     */
    public static class GraphSummary {
        private long nodeCount;
        private long edgeCount;
        /** 图库是否已有数据；false 表示空库，前端应显示"暂无图数据"而不是 0 个节点的图。 */
        private boolean ready;
        /** 存储实现（memory / neo4j），用于判断当前是演示档还是生产档。 */
        private String store;

        public GraphSummary() {
        }

        public GraphSummary(long nodeCount, long edgeCount, boolean ready, String store) {
            this.nodeCount = nodeCount;
            this.edgeCount = edgeCount;
            this.ready = ready;
            this.store = store;
        }

        public long getNodeCount() {
            return nodeCount;
        }

        public void setNodeCount(long nodeCount) {
            this.nodeCount = nodeCount;
        }

        public long getEdgeCount() {
            return edgeCount;
        }

        public void setEdgeCount(long edgeCount) {
            this.edgeCount = edgeCount;
        }

        public boolean isReady() {
            return ready;
        }

        public void setReady(boolean ready) {
            this.ready = ready;
        }

        public String getStore() {
            return store;
        }

        public void setStore(String store) {
            this.store = store;
        }
    }

    public static class WarningBrief {
        private long warningId;
        private String studentName;
        private String level;
        private String occurredAt;

        public WarningBrief() {
        }

        public WarningBrief(long warningId, String studentName, String level, String occurredAt) {
            this.warningId = warningId;
            this.studentName = studentName;
            this.level = level;
            this.occurredAt = occurredAt;
        }

        public long getWarningId() {
            return warningId;
        }

        public void setWarningId(long warningId) {
            this.warningId = warningId;
        }

        public String getStudentName() {
            return studentName;
        }

        public void setStudentName(String studentName) {
            this.studentName = studentName;
        }

        public String getLevel() {
            return level;
        }

        public void setLevel(String level) {
            this.level = level;
        }

        public String getOccurredAt() {
            return occurredAt;
        }

        public void setOccurredAt(String occurredAt) {
            this.occurredAt = occurredAt;
        }
    }

    public Kpi getKpi() {
        return kpi;
    }

    public void setKpi(Kpi kpi) {
        this.kpi = kpi;
    }

    public List<TrendPoint> getGrowthTrend() {
        return growthTrend;
    }

    public void setGrowthTrend(List<TrendPoint> growthTrend) {
        this.growthTrend = growthTrend;
    }

    public List<DeptShare> getDeptDistribution() {
        return deptDistribution;
    }

    public void setDeptDistribution(List<DeptShare> deptDistribution) {
        this.deptDistribution = deptDistribution;
    }

    public List<HotCourse> getHotCourses() {
        return hotCourses;
    }

    public void setHotCourses(List<HotCourse> hotCourses) {
        this.hotCourses = hotCourses;
    }

    public List<HeatCell> getActivityHeatmap() {
        return activityHeatmap;
    }

    public void setActivityHeatmap(List<HeatCell> activityHeatmap) {
        this.activityHeatmap = activityHeatmap;
    }

    public GraphSummary getGraphSummary() {
        return graphSummary;
    }

    public void setGraphSummary(GraphSummary graphSummary) {
        this.graphSummary = graphSummary;
    }

    public List<WarningBrief> getRealtimeWarnings() {
        return realtimeWarnings;
    }

    public void setRealtimeWarnings(List<WarningBrief> realtimeWarnings) {
        this.realtimeWarnings = realtimeWarnings;
    }

    public java.util.Map<String, String> getDataAsOf() {
        return dataAsOf;
    }

    public void setDataAsOf(java.util.Map<String, String> dataAsOf) {
        this.dataAsOf = dataAsOf;
    }

    public Map<String, String> getSources() {
        return sources;
    }

    public void setSources(Map<String, String> sources) {
        this.sources = sources;
    }

    public List<String> getDerivedBlocks() {
        return derivedBlocks;
    }

    public void setDerivedBlocks(List<String> derivedBlocks) {
        this.derivedBlocks = derivedBlocks;
    }
}
