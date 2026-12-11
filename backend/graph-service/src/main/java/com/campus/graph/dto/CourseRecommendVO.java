package com.campus.graph.dto;

/**
 * 图推荐出参（课程）—— 字段名与 docs/API契约.md §4.5 完全一致：
 * {@code {courseId, courseName, score, reason}}。
 *
 * <p>为什么不直接复用内部领域对象：契约是前后端与 G6 取数的共同约定，
 * 字段名必须逐字对齐，内部模型可以自由重构。
 */
public class CourseRecommendVO {

    private long courseId;
    private String courseName;
    private double score;
    private String reason;

    public CourseRecommendVO() {
    }

    public CourseRecommendVO(long courseId, String courseName, double score, String reason) {
        this.courseId = courseId;
        this.courseName = courseName;
        this.score = score;
        this.reason = reason;
    }

    public long getCourseId() {
        return courseId;
    }

    public void setCourseId(long courseId) {
        this.courseId = courseId;
    }

    public String getCourseName() {
        return courseName;
    }

    public void setCourseName(String courseName) {
        this.courseName = courseName;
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
