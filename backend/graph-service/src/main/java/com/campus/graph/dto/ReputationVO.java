package com.campus.graph.dto;

import java.util.List;

/**
 * 单个接单者的信誉出参。
 *
 * <p>项目负责人确认 K-01：信誉<b>拆成两个独立字段</b>，不合成一个数就对外交付：
 * <ul>
 *   <li>{@code ratingQuality}：评价质量分——自己收到的评价折算（本次取有效履约段的评价分均值，0-1）；</li>
 *   <li>{@code pagerankReputation}：被谁认可分——按任务到人的传播分归一化（0-1）。</li>
 * </ul>
 * 两者口径不同、来源不同，合成会让人分不清"分低是因为活干得差"还是"分低是因为没人愿意再找你"。
 *
 * <p>{@code reputation} 仍给出，作为排序与展示用的合成分（先验混合后），
 * 但它不替代两个分项：需要归因时读分项，需要排序时读它。
 * {@code pagerank} 保留原始未归一化值，供对账；{@code evidenceCount} 是计入的有效履约段数。
 */
public class ReputationVO {

    private String workerId;
    private String workerName;
    /** 合成分：alpha * 归一化传播分 + (1-alpha) * 先验，用于排序展示 */
    private double reputation;
    /** 评价质量分（0-1）：自己收到的评价折算，缺数据取中性 0.5 */
    private double ratingQuality;
    /** 被谁认可分（0-1）：传播分按本批最大值归一化 */
    private double pagerankReputation;
    /** 原始传播分（未归一化），供对账 */
    private double pagerank;
    private int evidenceCount;
    private boolean coldStart;
    private String scorer;
    private List<String> reasons;

    public ReputationVO() {
    }

    public ReputationVO(String workerId, String workerName, double reputation, double ratingQuality,
                        double pagerankReputation, double pagerank, int evidenceCount, boolean coldStart,
                        String scorer, List<String> reasons) {
        this.workerId = workerId;
        this.workerName = workerName;
        this.reputation = reputation;
        this.ratingQuality = ratingQuality;
        this.pagerankReputation = pagerankReputation;
        this.pagerank = pagerank;
        this.evidenceCount = evidenceCount;
        this.coldStart = coldStart;
        this.scorer = scorer;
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

    public double getReputation() {
        return reputation;
    }

    public void setReputation(double reputation) {
        this.reputation = reputation;
    }

    public double getRatingQuality() {
        return ratingQuality;
    }

    public void setRatingQuality(double ratingQuality) {
        this.ratingQuality = ratingQuality;
    }

    public double getPagerankReputation() {
        return pagerankReputation;
    }

    public void setPagerankReputation(double pagerankReputation) {
        this.pagerankReputation = pagerankReputation;
    }

    public double getPagerank() {
        return pagerank;
    }

    public void setPagerank(double pagerank) {
        this.pagerank = pagerank;
    }

    public int getEvidenceCount() {
        return evidenceCount;
    }

    public void setEvidenceCount(int evidenceCount) {
        this.evidenceCount = evidenceCount;
    }

    public boolean isColdStart() {
        return coldStart;
    }

    public void setColdStart(boolean coldStart) {
        this.coldStart = coldStart;
    }

    public String getScorer() {
        return scorer;
    }

    public void setScorer(String scorer) {
        this.scorer = scorer;
    }

    public List<String> getReasons() {
        return reasons;
    }

    public void setReasons(List<String> reasons) {
        this.reasons = reasons;
    }
}
