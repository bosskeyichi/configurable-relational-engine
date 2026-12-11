package com.campus.user.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 画像出参（API 契约 §2.3，字段名冻结；金额以字符串返回避免浮点误差）。
 */
public class PortraitVO {

    private Long studentId;
    private String name;
    private String deptName;
    private String className;
    private String activityLevel;
    private BigDecimal potentialScore;
    private Map<String, BigDecimal> components;
    private List<String> interestTags;
    private String communityLabel;
    private Map<String, Object> metrics;
    private String dataAsOf;
    private String algoVersion;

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
    public Map<String, BigDecimal> getComponents() { return components; }
    public void setComponents(Map<String, BigDecimal> components) { this.components = components; }
    public List<String> getInterestTags() { return interestTags; }
    public void setInterestTags(List<String> interestTags) { this.interestTags = interestTags; }
    public String getCommunityLabel() { return communityLabel; }
    public void setCommunityLabel(String communityLabel) { this.communityLabel = communityLabel; }
    public Map<String, Object> getMetrics() { return metrics; }
    public void setMetrics(Map<String, Object> metrics) { this.metrics = metrics; }
    public String getDataAsOf() { return dataAsOf; }
    public void setDataAsOf(String dataAsOf) { this.dataAsOf = dataAsOf; }
    public String getAlgoVersion() { return algoVersion; }
    public void setAlgoVersion(String algoVersion) { this.algoVersion = algoVersion; }
}
