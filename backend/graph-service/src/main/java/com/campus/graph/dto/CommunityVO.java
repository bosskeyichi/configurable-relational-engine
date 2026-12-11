package com.campus.graph.dto;

import java.util.ArrayList;
import java.util.List;

/**
 * 社群分布出参（docs/API契约.md §4.4）。
 */
public class CommunityVO {

    private String label;
    private Long communityId;
    private int studentCount;
    private double avgPotential;
    private List<String> topDepts = new ArrayList<>();

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public Long getCommunityId() {
        return communityId;
    }

    public void setCommunityId(Long communityId) {
        this.communityId = communityId;
    }

    public int getStudentCount() {
        return studentCount;
    }

    public void setStudentCount(int studentCount) {
        this.studentCount = studentCount;
    }

    public double getAvgPotential() {
        return avgPotential;
    }

    public void setAvgPotential(double avgPotential) {
        this.avgPotential = avgPotential;
    }

    public List<String> getTopDepts() {
        return topDepts;
    }

    public void setTopDepts(List<String> topDepts) {
        this.topDepts = topDepts == null ? new ArrayList<>() : topDepts;
    }
}
