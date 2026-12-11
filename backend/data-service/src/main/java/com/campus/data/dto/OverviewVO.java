package com.campus.data.dto;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 数据概览出参（API 契约 §3.1）。
 *
 * <p>lagSeconds 用于核对 ADR-05 的 CDC 入湖 P95≤60s：= 现在 − 最近一次 Hudi commit 时间。
 * Hudi 未接入时该值取 ods_consume 最新写入时间，口径更严格（业务时间而非 commit 时间）。
 */
public class OverviewVO {

    private long studentTotal;
    private long courseTotal;
    private long teacherTotal;
    private long clubTotal;
    private Map<String, Long> odsRowCounts;
    private List<HudiTableVO> hudiTables;
    private LocalDateTime dataAsOf;

    public long getStudentTotal() { return studentTotal; }
    public void setStudentTotal(long studentTotal) { this.studentTotal = studentTotal; }
    public long getCourseTotal() { return courseTotal; }
    public void setCourseTotal(long courseTotal) { this.courseTotal = courseTotal; }
    public long getTeacherTotal() { return teacherTotal; }
    public void setTeacherTotal(long teacherTotal) { this.teacherTotal = teacherTotal; }
    public long getClubTotal() { return clubTotal; }
    public void setClubTotal(long clubTotal) { this.clubTotal = clubTotal; }
    public Map<String, Long> getOdsRowCounts() { return odsRowCounts; }
    public void setOdsRowCounts(Map<String, Long> odsRowCounts) { this.odsRowCounts = odsRowCounts; }
    public List<HudiTableVO> getHudiTables() { return hudiTables; }
    public void setHudiTables(List<HudiTableVO> hudiTables) { this.hudiTables = hudiTables; }
    public LocalDateTime getDataAsOf() { return dataAsOf; }
    public void setDataAsOf(LocalDateTime dataAsOf) { this.dataAsOf = dataAsOf; }
}
