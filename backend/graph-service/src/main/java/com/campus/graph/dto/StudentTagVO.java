package com.campus.graph.dto;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 学生图标签出参（docs/API契约.md §4.2）。
 */
public class StudentTagVO {

    private String studentId;
    private String name;
    private String communityLabel;
    private Long communityId;
    /** 影响力：该生 PageRank 归一化到 0-1 */
    private Double influence;
    private Map<String, Object> connectivity = new LinkedHashMap<>();

    public String getStudentId() {
        return studentId;
    }

    public void setStudentId(String studentId) {
        this.studentId = studentId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getCommunityLabel() {
        return communityLabel;
    }

    public void setCommunityLabel(String communityLabel) {
        this.communityLabel = communityLabel;
    }

    public Long getCommunityId() {
        return communityId;
    }

    public void setCommunityId(Long communityId) {
        this.communityId = communityId;
    }

    public Double getInfluence() {
        return influence;
    }

    public void setInfluence(Double influence) {
        this.influence = influence;
    }

    public Map<String, Object> getConnectivity() {
        return connectivity;
    }

    public void setConnectivity(Map<String, Object> connectivity) {
        this.connectivity = connectivity == null ? new LinkedHashMap<>() : connectivity;
    }
}
