package com.campus.graph.domain;

import java.util.Arrays;
import java.util.Optional;

/**
 * 图关系类型，见 docs/数据库设计.md §12.2 与 docs/架构设计.md §6.1。
 */
public enum RelationType implements RelationTypeRef {

    TAKES("Student", "Course", "选修"),
    TEACHES("Teacher", "Course", "讲授"),
    JOINS("Student", "Club", "加入"),
    LIVES_IN("Student", "Dorm", "住宿"),
    ROOMMATE("Student", "Student", "室友"),
    BELONGS_TO("Student", "Major", "属于专业"),
    IN_DEPT("Node", "Dept", "隶属院系"),
    PREREQUISITE("Course", "Course", "先修");

    private final String from;
    private final String to;
    private final String cnName;

    RelationType(String from, String to, String cnName) {
        this.from = from;
        this.to = to;
        this.cnName = cnName;
    }

    @Override
    public String key() {
        return name();
    }

    @Override
    public String getFrom() {
        return from;
    }

    @Override
    public String getTo() {
        return to;
    }

    @Override
    public String getCnName() {
        return cnName;
    }

    public static Optional<RelationType> of(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(v -> v.name().equalsIgnoreCase(text.trim())).findFirst();
    }

    public static RelationType require(String text) {
        return of(text).orElseThrow(() -> new com.campus.graph.common.BizException(
                com.campus.graph.common.ErrorCode.PARAM_INVALID, "未知关系类型 " + text));
    }

    /**
     * 校验关系两端类型是否匹配（IN_DEPT 的 from 允许 COURSE/TEACHER）。
     */
    public boolean allows(NodeType fromType, NodeType toType) {
        if (this == IN_DEPT) {
            return (fromType == NodeType.COURSE || fromType == NodeType.TEACHER) && toType == NodeType.DEPT;
        }
        return fromType.getLabel().equalsIgnoreCase(from) && toType.getLabel().equalsIgnoreCase(to);
    }

    /** 接口版本：存储层只拿到 GraphTypeRef，按标签比较。IN_DEPT 的多端规则同样生效。 */
    @Override
    public boolean allows(GraphTypeRef fromType, GraphTypeRef toType) {
        if (this == IN_DEPT) {
            String f = fromType.getLabel();
            return ("Course".equalsIgnoreCase(f) || "Teacher".equalsIgnoreCase(f))
                    && "Dept".equalsIgnoreCase(toType.getLabel());
        }
        return fromType.getLabel().equalsIgnoreCase(from) && toType.getLabel().equalsIgnoreCase(to);
    }
}
