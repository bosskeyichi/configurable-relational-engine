package com.campus.graph.domain;

/**
 * 推荐项，字段与 docs/API契约.md §4.5 出参一致：{targetId, name, score, reason}。
 */
public class RecommendItem {

    private long targetId;
    private String targetName;
    private double score;
    private String reason;

    public RecommendItem() {
    }

    public RecommendItem(long targetId, String targetName, double score, String reason) {
        this.targetId = targetId;
        this.targetName = targetName;
        this.score = score;
        this.reason = reason;
    }

    public long getTargetId() {
        return targetId;
    }

    public void setTargetId(long targetId) {
        this.targetId = targetId;
    }

    public String getTargetName() {
        return targetName;
    }

    public void setTargetName(String targetName) {
        this.targetName = targetName;
    }

    public double getScore() {
        return score;
    }

    public void setScore(double score) {
        this.score = score;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
