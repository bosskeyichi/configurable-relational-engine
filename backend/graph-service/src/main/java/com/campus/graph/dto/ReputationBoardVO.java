package com.campus.graph.dto;

import java.util.List;

/**
 * 信誉榜出参。{@code total} 是参与排名的接单者总数而不是返回条数，
 * 前端要能显示"共 N 人"——只回 items 的话分不清是只有 5 个人还是截断到了 5 条。
 */
public class ReputationBoardVO {

    private String scorer;
    private int total;
    private List<ReputationVO> items;

    public ReputationBoardVO() {
    }

    public ReputationBoardVO(String scorer, int total, List<ReputationVO> items) {
        this.scorer = scorer;
        this.total = total;
        this.items = items;
    }

    public String getScorer() {
        return scorer;
    }

    public void setScorer(String scorer) {
        this.scorer = scorer;
    }

    public int getTotal() {
        return total;
    }

    public void setTotal(int total) {
        this.total = total;
    }

    public List<ReputationVO> getItems() {
        return items;
    }

    public void setItems(List<ReputationVO> items) {
        this.items = items;
    }
}
