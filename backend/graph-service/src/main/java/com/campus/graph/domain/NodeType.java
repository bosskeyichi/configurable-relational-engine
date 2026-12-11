package com.campus.graph.domain;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * 图节点类型。Neo4j 标签与 Cypher 里用大写，对外（G6）用小写类别。
 * 见 docs/数据库设计.md §12.1。
 */
public enum NodeType implements GraphTypeRef {

    STUDENT("Student", "S", "学生"),
    COURSE("Course", "C", "课程"),
    TEACHER("Teacher", "T", "教师"),
    CLUB("Club", "B", "社团"),
    DORM("Dorm", "D", "宿舍"),
    DEPT("Dept", "DP", "院系"),
    MAJOR("Major", "M", "专业");

    private final String label;
    private final String idPrefix;
    private final String cnName;

    NodeType(String label, String idPrefix, String cnName) {
        this.label = label;
        this.idPrefix = idPrefix;
        this.cnName = cnName;
    }

    @Override
    public String getLabel() {
        return label;
    }

    @Override
    public String getCnName() {
        return cnName;
    }

    /**
     * 图内全局唯一 id：{@code S:20210001}，再按当前租户加前缀（default 不加）。
     *
     * <p>枚举场景与配置驱动场景走同一条 id 规则，否则同一张图里两种节点的租户语义会不一致。
     */
    @Override
    public String globalId(Object rawId) {
        return GraphIds.apply(idPrefix + ":" + rawId);
    }

    /** 业务主键属性名，如 Student.studentId */
    @Override
    public String keyProperty() {
        return label.substring(0, 1).toLowerCase(Locale.ROOT) + label.substring(1) + "Id";
    }

    public static Optional<NodeType> of(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        String t = text.trim();
        return Arrays.stream(values())
                .filter(v -> v.name().equalsIgnoreCase(t) || v.label.equalsIgnoreCase(t))
                .findFirst();
    }

    /** Cypher 中拼接标签前先校验，避免字符串注入 */
    public static NodeType require(String text) {
        return of(text).orElseThrow(() -> new com.campus.graph.common.BizException(
                com.campus.graph.common.ErrorCode.PARAM_INVALID, "未知节点类型 " + text));
    }
}
