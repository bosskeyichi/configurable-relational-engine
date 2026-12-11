package com.campus.user.dto;

/**
 * 可能认识的人（API 契约 §2.5）。
 */
public class ClassmateVO {

    private Long studentId;
    private String name;
    private String reason;
    private Double similarity;

    public ClassmateVO() {
    }

    public ClassmateVO(Long studentId, String name, String reason, Double similarity) {
        this.studentId = studentId;
        this.name = name;
        this.reason = reason;
        this.similarity = similarity;
    }

    public Long getStudentId() { return studentId; }
    public void setStudentId(Long studentId) { this.studentId = studentId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public Double getSimilarity() { return similarity; }
    public void setSimilarity(Double similarity) { this.similarity = similarity; }
}
