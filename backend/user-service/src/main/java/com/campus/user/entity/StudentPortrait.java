package com.campus.user.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 画像宽表（数据库设计 §3.2，ADR-08/ADR-09）。由 Spark 批处理 T+1 回写，本服务只读。
 */
@TableName("student_portrait")
public class StudentPortrait {

    @TableId
    private Long studentId;
    private String interestTags;
    private String activityLevel;
    private BigDecimal potentialScore;
    private BigDecimal scoreComponent;
    private BigDecimal borrowComponent;
    private BigDecimal courseBreadthComponent;
    private BigDecimal clubComponent;
    private BigDecimal honorComponent;
    private String communityLabel;
    private Integer failCourseCount;
    private BigDecimal gpa;
    private BigDecimal consumeAvg30d;
    private Integer borrowCount90d;
    private Integer libGateCount30d;
    private Integer loginCount30d;
    private BigDecimal activityRaw;
    private LocalDateTime dataAsOf;
    private String algoVersion;
    private LocalDateTime updatedAt;

    public Long getStudentId() {
        return studentId;
    }

    public void setStudentId(Long studentId) {
        this.studentId = studentId;
    }

    public String getInterestTags() {
        return interestTags;
    }

    public void setInterestTags(String interestTags) {
        this.interestTags = interestTags;
    }

    public String getActivityLevel() {
        return activityLevel;
    }

    public void setActivityLevel(String activityLevel) {
        this.activityLevel = activityLevel;
    }

    public BigDecimal getPotentialScore() {
        return potentialScore;
    }

    public void setPotentialScore(BigDecimal potentialScore) {
        this.potentialScore = potentialScore;
    }

    public BigDecimal getScoreComponent() {
        return scoreComponent;
    }

    public void setScoreComponent(BigDecimal scoreComponent) {
        this.scoreComponent = scoreComponent;
    }

    public BigDecimal getBorrowComponent() {
        return borrowComponent;
    }

    public void setBorrowComponent(BigDecimal borrowComponent) {
        this.borrowComponent = borrowComponent;
    }

    public BigDecimal getCourseBreadthComponent() {
        return courseBreadthComponent;
    }

    public void setCourseBreadthComponent(BigDecimal courseBreadthComponent) {
        this.courseBreadthComponent = courseBreadthComponent;
    }

    public BigDecimal getClubComponent() {
        return clubComponent;
    }

    public void setClubComponent(BigDecimal clubComponent) {
        this.clubComponent = clubComponent;
    }

    public BigDecimal getHonorComponent() {
        return honorComponent;
    }

    public void setHonorComponent(BigDecimal honorComponent) {
        this.honorComponent = honorComponent;
    }

    public String getCommunityLabel() {
        return communityLabel;
    }

    public void setCommunityLabel(String communityLabel) {
        this.communityLabel = communityLabel;
    }

    public Integer getFailCourseCount() {
        return failCourseCount;
    }

    public void setFailCourseCount(Integer failCourseCount) {
        this.failCourseCount = failCourseCount;
    }

    public BigDecimal getGpa() {
        return gpa;
    }

    public void setGpa(BigDecimal gpa) {
        this.gpa = gpa;
    }

    public BigDecimal getConsumeAvg30d() {
        return consumeAvg30d;
    }

    public void setConsumeAvg30d(BigDecimal consumeAvg30d) {
        this.consumeAvg30d = consumeAvg30d;
    }

    public Integer getBorrowCount90d() {
        return borrowCount90d;
    }

    public void setBorrowCount90d(Integer borrowCount90d) {
        this.borrowCount90d = borrowCount90d;
    }

    public Integer getLibGateCount30d() {
        return libGateCount30d;
    }

    public void setLibGateCount30d(Integer libGateCount30d) {
        this.libGateCount30d = libGateCount30d;
    }

    public Integer getLoginCount30d() {
        return loginCount30d;
    }

    public void setLoginCount30d(Integer loginCount30d) {
        this.loginCount30d = loginCount30d;
    }

    public BigDecimal getActivityRaw() {
        return activityRaw;
    }

    public void setActivityRaw(BigDecimal activityRaw) {
        this.activityRaw = activityRaw;
    }

    public LocalDateTime getDataAsOf() {
        return dataAsOf;
    }

    public void setDataAsOf(LocalDateTime dataAsOf) {
        this.dataAsOf = dataAsOf;
    }

    public String getAlgoVersion() {
        return algoVersion;
    }

    public void setAlgoVersion(String algoVersion) {
        this.algoVersion = algoVersion;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
