package com.campus.realtime.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 预警事件数据库行（{@code campus_realtime.warning_event}，docs/数据库设计.md §6.2）。
 */
public class WarningEventRow {

    private Long id;
    /** 所属租户。出参显式带上，前端不必从 subjectId 反推是哪个租户的告警。 */
    private String tenantId;
    /** 学生消费告警才有；轨迹告警主体是骑手，这一列为 null。 */
    private Long studentId;
    private String studentName;
    private Long classId;
    private String ruleCode;
    private String level;
    private String status;
    /** 告警主体类型：STUDENT（消费）/ COURIER（轨迹）。与 subjectId 一起替代"只有学生"的旧假设。 */
    private String subjectType;
    /** 主体业务 id：学生用数字 id 的字符串形式，骑手用图上的 {@code CR:1001}。 */
    private String subjectId;
    /** 去重桶：{@code D:yyyy-MM-dd}（日）或 {@code H:yyyyMMddHH}（小时），与唯一键配合。 */
    private String bucket;
    private LocalDateTime occurredAt;
    private LocalDate bizDate;
    private String detailJson;
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** 跟进记录（详情接口返回 followUps[]，来自 warning_follow_up_mirror）。 */
    private List<FollowUpView> followUps = new ArrayList<>();

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getStudentId() {
        return studentId;
    }

    public void setStudentId(Long studentId) {
        this.studentId = studentId;
    }

    public String getStudentName() {
        return studentName;
    }

    public void setStudentName(String studentName) {
        this.studentName = studentName;
    }

    public Long getClassId() {
        return classId;
    }

    public void setClassId(Long classId) {
        this.classId = classId;
    }

    public String getRuleCode() {
        return ruleCode;
    }

    public void setRuleCode(String ruleCode) {
        this.ruleCode = ruleCode;
    }

    public String getLevel() {
        return level;
    }

    public void setLevel(String level) {
        this.level = level;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getOccurredAt() {
        return occurredAt;
    }

    public void setOccurredAt(LocalDateTime occurredAt) {
        this.occurredAt = occurredAt;
    }

    public LocalDate getBizDate() {
        return bizDate;
    }

    public void setBizDate(LocalDate bizDate) {
        this.bizDate = bizDate;
    }

    public String getDetailJson() {
        return detailJson;
    }

    public void setDetailJson(String detailJson) {
        this.detailJson = detailJson;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getSubjectType() {
        return subjectType;
    }

    public void setSubjectType(String subjectType) {
        this.subjectType = subjectType;
    }

    public String getSubjectId() {
        return subjectId;
    }

    public void setSubjectId(String subjectId) {
        this.subjectId = subjectId;
    }

    public String getBucket() {
        return bucket;
    }

    public void setBucket(String bucket) {
        this.bucket = bucket;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public List<FollowUpView> getFollowUps() {
        return followUps;
    }

    public void setFollowUps(List<FollowUpView> followUps) {
        this.followUps = followUps;
    }

    /** 明细金额列表（供接口序列化与校验展示）。 */
    public BigDecimal amountSum() {
        return BigDecimal.ZERO;
    }
}
