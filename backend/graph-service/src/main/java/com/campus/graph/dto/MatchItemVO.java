package com.campus.graph.dto;

import java.util.List;

/**
 * 双边匹配的单条候选，字段名与 docs/API契约.md §4.10 逐字对齐：
 * {@code workerId, workerName, finalScore, demandSideScore, supplySideScore, reasons}。
 *
 * <p>为什么不直接回内部评分对象：契约是前端取数的共同约定，内部模型要能自由重构。
 */
public class MatchItemVO {

    private String workerId;
    private String workerName;
    private double finalScore;
    private double demandSideScore;
    private double supplySideScore;
    private List<String> reasons;

    public MatchItemVO() {
    }

    public MatchItemVO(String workerId, String workerName, double finalScore,
                       double demandSideScore, double supplySideScore, List<String> reasons) {
        this.workerId = workerId;
        this.workerName = workerName;
        this.finalScore = finalScore;
        this.demandSideScore = demandSideScore;
        this.supplySideScore = supplySideScore;
        this.reasons = reasons;
    }

    public String getWorkerId() {
        return workerId;
    }

    public void setWorkerId(String workerId) {
        this.workerId = workerId;
    }

    public String getWorkerName() {
        return workerName;
    }

    public void setWorkerName(String workerName) {
        this.workerName = workerName;
    }

    public double getFinalScore() {
        return finalScore;
    }

    public void setFinalScore(double finalScore) {
        this.finalScore = finalScore;
    }

    public double getDemandSideScore() {
        return demandSideScore;
    }

    public void setDemandSideScore(double demandSideScore) {
        this.demandSideScore = demandSideScore;
    }

    public double getSupplySideScore() {
        return supplySideScore;
    }

    public void setSupplySideScore(double supplySideScore) {
        this.supplySideScore = supplySideScore;
    }

    public List<String> getReasons() {
        return reasons;
    }

    public void setReasons(List<String> reasons) {
        this.reasons = reasons;
    }
}
