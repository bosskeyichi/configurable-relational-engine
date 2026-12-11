package com.campus.graph.dto;

/**
 * 图推荐出参（社团）—— docs/API契约.md §4.6「出参结构同 4.5」，
 * 因此除字段名改为 clubId/clubName 外，结构与 §4.5 一致。
 */
public class ClubRecommendVO {

    private long clubId;
    private String clubName;
    private double score;
    private String reason;

    public ClubRecommendVO() {
    }

    public ClubRecommendVO(long clubId, String clubName, double score, String reason) {
        this.clubId = clubId;
        this.clubName = clubName;
        this.score = score;
        this.reason = reason;
    }

    public long getClubId() {
        return clubId;
    }

    public void setClubId(long clubId) {
        this.clubId = clubId;
    }

    public String getClubName() {
        return clubName;
    }

    public void setClubName(String clubName) {
        this.clubName = clubName;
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
