package com.campus.graph.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一批待导入的图数据（学生-课程-教师-社团-宿舍多维关系）。
 *
 * <p>结构化程度刻意做得"笨"一点：{@code Map} 属性 + 显式关系列表，
 * 这样 Spark 导出的 CSV 可以用同一结构反序列化，不需要为每张表写一个 DTO。
 */
public class GraphDataset {

    private List<NodeRow> depts = new ArrayList<>();
    private List<NodeRow> majors = new ArrayList<>();
    private List<NodeRow> students = new ArrayList<>();
    private List<NodeRow> teachers = new ArrayList<>();
    private List<NodeRow> courses = new ArrayList<>();
    private List<NodeRow> clubs = new ArrayList<>();
    private List<NodeRow> dorms = new ArrayList<>();

    private List<EdgeRow> takes = new ArrayList<>();
    private List<EdgeRow> teaches = new ArrayList<>();
    private List<EdgeRow> joins = new ArrayList<>();
    private List<EdgeRow> livesIn = new ArrayList<>();
    private List<EdgeRow> roommates = new ArrayList<>();
    private List<EdgeRow> belongsTo = new ArrayList<>();
    private List<EdgeRow> courseInDept = new ArrayList<>();
    private List<EdgeRow> prerequisites = new ArrayList<>();

    /**
     * 通用节点/边列表：承载任意场景包，不依赖 campus 的固定字段。
     *
     * <p>为什么要有这一组：上面 7 个 {@code List<NodeRow>} 是 campus 场景的硬编码结构
     * （depts/majors/students/...）。切到 service-dispatch 或 service-errand 后，
     * 实体是 requester/worker/task，这些字段一个都对不上，于是「灌图」这件事
     * 只能在 campus 场景做——接单页切过去之后永远是空图。
     *
     * <p>这里补一组按 graphLabel 索引的通用结构：key 是图库标签，
     * value 是该类型的节点行。导入时优先用这组，非空就忽略上面的硬编码字段。
     * 老路径保持原样，不破坏既有演示与 Spark 导入。
     */
    private Map<String, List<NodeRow>> genericNodes = new LinkedHashMap<>();
    private List<GenericEdge> genericEdges = new ArrayList<>();

    /**
     * graphLabel → idPrefix 映射。
     *
     * <p>必须有它：存储层的全局 id 是 {@code idPrefix + ":" + rawId}，
     * 而业务层（OrderStoryService 等）查节点时按场景配置的 idPrefix 拼 id。
     * 导入时若拿不到真实前缀、只能用空串，写进去的 gid 就是 {@code ":0001"}，
     * 业务层按 {@code "Requester:0001"} 去查必然查不到——实测表现为「图里有节点，
     * 但发布任务报『起点节点不存在』」。
     */
    private Map<String, String> genericIdPrefixes = new LinkedHashMap<>();

    public Map<String, String> getGenericIdPrefixes() {
        return genericIdPrefixes;
    }

    public void setGenericIdPrefixes(Map<String, String> v) {
        this.genericIdPrefixes = v == null ? new LinkedHashMap<>() : v;
    }

    public Map<String, List<NodeRow>> getGenericNodes() {
        return genericNodes;
    }

    public void setGenericNodes(Map<String, List<NodeRow>> genericNodes) {
        this.genericNodes = genericNodes == null ? new LinkedHashMap<>() : genericNodes;
    }

    public List<GenericEdge> getGenericEdges() {
        return genericEdges;
    }

    public void setGenericEdges(List<GenericEdge> genericEdges) {
        this.genericEdges = genericEdges == null ? new ArrayList<>() : genericEdges;
    }

    /** 通用边：两端用「标签 + 业务 id」定位，不引用 campus 的关系枚举。 */
    public static class GenericEdge {
        private String fromLabel;
        private String fromId;
        private String relation;
        private String toLabel;
        private String toId;
        private Map<String, Object> props = new LinkedHashMap<>();
        /** 生效时间（ISO-8601）。为空表示静态归属，不参与时间窗过滤。 */
        private String validFrom;

        public String getValidFrom() { return validFrom; }
        public void setValidFrom(String v) { this.validFrom = v; }

        public String getFromLabel() { return fromLabel; }
        public void setFromLabel(String v) { this.fromLabel = v; }
        public String getFromId() { return fromId; }
        public void setFromId(String v) { this.fromId = v; }
        public String getRelation() { return relation; }
        public void setRelation(String v) { this.relation = v; }
        public String getToLabel() { return toLabel; }
        public void setToLabel(String v) { this.toLabel = v; }
        public String getToId() { return toId; }
        public void setToId(String v) { this.toId = v; }
        public Map<String, Object> getProps() { return props; }
        public void setProps(Map<String, Object> v) { this.props = v == null ? new LinkedHashMap<>() : v; }
    }

    public List<NodeRow> getDepts() {
        return depts;
    }

    public void setDepts(List<NodeRow> depts) {
        this.depts = depts == null ? new ArrayList<>() : depts;
    }

    public List<NodeRow> getMajors() {
        return majors;
    }

    public void setMajors(List<NodeRow> majors) {
        this.majors = majors == null ? new ArrayList<>() : majors;
    }

    public List<NodeRow> getStudents() {
        return students;
    }

    public void setStudents(List<NodeRow> students) {
        this.students = students == null ? new ArrayList<>() : students;
    }

    public List<NodeRow> getTeachers() {
        return teachers;
    }

    public void setTeachers(List<NodeRow> teachers) {
        this.teachers = teachers == null ? new ArrayList<>() : teachers;
    }

    public List<NodeRow> getCourses() {
        return courses;
    }

    public void setCourses(List<NodeRow> courses) {
        this.courses = courses == null ? new ArrayList<>() : courses;
    }

    public List<NodeRow> getClubs() {
        return clubs;
    }

    public void setClubs(List<NodeRow> clubs) {
        this.clubs = clubs == null ? new ArrayList<>() : clubs;
    }

    public List<NodeRow> getDorms() {
        return dorms;
    }

    public void setDorms(List<NodeRow> dorms) {
        this.dorms = dorms == null ? new ArrayList<>() : dorms;
    }

    public List<EdgeRow> getTakes() {
        return takes;
    }

    public void setTakes(List<EdgeRow> takes) {
        this.takes = takes == null ? new ArrayList<>() : takes;
    }

    public List<EdgeRow> getTeaches() {
        return teaches;
    }

    public void setTeaches(List<EdgeRow> teaches) {
        this.teaches = teaches == null ? new ArrayList<>() : teaches;
    }

    public List<EdgeRow> getJoins() {
        return joins;
    }

    public void setJoins(List<EdgeRow> joins) {
        this.joins = joins == null ? new ArrayList<>() : joins;
    }

    public List<EdgeRow> getLivesIn() {
        return livesIn;
    }

    public void setLivesIn(List<EdgeRow> livesIn) {
        this.livesIn = livesIn == null ? new ArrayList<>() : livesIn;
    }

    public List<EdgeRow> getRoommates() {
        return roommates;
    }

    public void setRoommates(List<EdgeRow> roommates) {
        this.roommates = roommates == null ? new ArrayList<>() : roommates;
    }

    public List<EdgeRow> getBelongsTo() {
        return belongsTo;
    }

    public void setBelongsTo(List<EdgeRow> belongsTo) {
        this.belongsTo = belongsTo == null ? new ArrayList<>() : belongsTo;
    }

    public List<EdgeRow> getCourseInDept() {
        return courseInDept;
    }

    public void setCourseInDept(List<EdgeRow> courseInDept) {
        this.courseInDept = courseInDept == null ? new ArrayList<>() : courseInDept;
    }

    public List<EdgeRow> getPrerequisites() {
        return prerequisites;
    }

    public void setPrerequisites(List<EdgeRow> prerequisites) {
        this.prerequisites = prerequisites == null ? new ArrayList<>() : prerequisites;
    }

    /** 节点行：业务主键 + 属性 */
    public static class NodeRow {
        private String id;
        private Map<String, Object> props = new LinkedHashMap<>();

        public NodeRow() {
        }

        public NodeRow(String id, Map<String, Object> props) {
            this.id = id;
            this.props = props == null ? new LinkedHashMap<>() : props;
        }

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Map<String, Object> getProps() {
            return props;
        }

        public void setProps(Map<String, Object> props) {
            this.props = props == null ? new LinkedHashMap<>() : props;
        }
    }

    /**
     * 边行：起点业务主键 + 终点（支持全局 id） + 属性 + 生效时间。
     *
     * <p>为什么要带 validFrom：没有它，所有边都落在「现在」这一个时刻，
     * 时间窗查询（asOf）看不出任何差异——历史视图与当前视图一模一样，
     * 用的人会以为回放功能坏了。只有边真的分布在时间轴上，回放才有意义。
     */
    public static class EdgeRow {
        private String from;
        private String to;
        private Map<String, Object> props = new LinkedHashMap<>();
        /** 生效时间（ISO-8601）。为空表示「一直有效」，写入时按当前时间处理。 */
        private String validFrom;

        public EdgeRow() {
        }

        public EdgeRow(String from, String to, Map<String, Object> props) {
            this.from = from;
            this.to = to;
            this.props = props == null ? new LinkedHashMap<>() : props;
        }

        public EdgeRow(String from, String to, Map<String, Object> props, String validFrom) {
            this(from, to, props);
            this.validFrom = validFrom;
        }

        public String getValidFrom() {
            return validFrom;
        }

        public void setValidFrom(String validFrom) {
            this.validFrom = validFrom;
        }

        public String getFrom() {
            return from;
        }

        public void setFrom(String from) {
            this.from = from;
        }

        public String getTo() {
            return to;
        }

        public void setTo(String to) {
            this.to = to;
        }

        public Map<String, Object> getProps() {
            return props;
        }

        public void setProps(Map<String, Object> props) {
            this.props = props == null ? new LinkedHashMap<>() : props;
        }
    }
}
