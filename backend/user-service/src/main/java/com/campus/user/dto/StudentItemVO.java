package com.campus.user.dto;

import java.math.BigDecimal;

/**
 * 学生分页项（API 契约 §2.7）。
 */
public class StudentItemVO {

    private Long studentId;
    private String name;
    private String deptName;
    private String className;
    private String activityLevel;
    private BigDecimal potentialScore;
    private Integer failCourseCount;
    private String dataAsOf;

    public Long getStudentId() { return studentId; }
    public void setStudentId(Long studentId) { this.studentId = studentId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDeptName() { return deptName; }
    public void setDeptName(String deptName) { this.deptName = deptName; }
    public String getClassName() { return className; }
    public void setClassName(String className) { this.className = className; }
    public String getActivityLevel() { return activityLevel; }
    public void setActivityLevel(String activityLevel) { this.activityLevel = activityLevel; }
    public BigDecimal getPotentialScore() { return potentialScore; }
    public void setPotentialScore(BigDecimal potentialScore) { this.potentialScore = potentialScore; }
    public Integer getFailCourseCount() { return failCourseCount; }
    public void setFailCourseCount(Integer failCourseCount) { this.failCourseCount = failCourseCount; }
    public String getDataAsOf() { return dataAsOf; }
    public void setDataAsOf(String dataAsOf) { this.dataAsOf = dataAsOf; }
}
