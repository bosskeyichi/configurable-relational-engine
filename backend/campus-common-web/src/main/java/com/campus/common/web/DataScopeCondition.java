package com.campus.common.web;

/**
 * 数据范围查询条件载体（可变）。Controller 新建实例传入 Service，
 * {@link DataScopeAspect} 在方法执行前按当前用户 scope 填充，Mapper 据此拼接 SQL 条件。
 */
public class DataScopeCondition {

    /** SELF：限定学生/用户自身 ID。 */
    private Long selfId;

    /** CLASS：限定班级 ID。 */
    private Long classId;

    /** COLLEGE：限定院系 ID。 */
    private Long collegeId;

    /** ALL：无附加条件。 */
    private boolean unrestricted;

    /** TEACHER 授课范围：由外部解析的学生 ID 集合；为空表示不可见任何学生。 */
    private java.util.Set<Long> teachingStudentIds;

    public static DataScopeCondition empty() {
        return new DataScopeCondition();
    }

    public Long getSelfId() {
        return selfId;
    }

    public void setSelfId(Long selfId) {
        this.selfId = selfId;
    }

    public Long getClassId() {
        return classId;
    }

    public void setClassId(Long classId) {
        this.classId = classId;
    }

    public Long getCollegeId() {
        return collegeId;
    }

    public void setCollegeId(Long collegeId) {
        this.collegeId = collegeId;
    }

    public boolean isUnrestricted() {
        return unrestricted;
    }

    public void setUnrestricted(boolean unrestricted) {
        this.unrestricted = unrestricted;
    }

    public java.util.Set<Long> getTeachingStudentIds() {
        return teachingStudentIds;
    }

    public void setTeachingStudentIds(java.util.Set<Long> teachingStudentIds) {
        this.teachingStudentIds = teachingStudentIds;
    }

    public boolean hasTeachingFilter() {
        return teachingStudentIds != null;
    }
}
