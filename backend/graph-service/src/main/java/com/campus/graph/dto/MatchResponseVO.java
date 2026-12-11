package com.campus.graph.dto;

import java.util.List;

/**
 * 双边匹配出参，字段名与 docs/API契约.md §4.10 逐字对齐：
 * {@code taskId, taskName, scorer, asOf, items}。
 *
 * <p>{@code scorer} 回评分器标识（如 equal-weight），前端据此判断口径版本；
 * 换权重就换标识，不跨版本比总分。
 *
 * <p>{@code asOf} 回本次时间窗判定时刻，格式与 §4.10 示例一致
 * （{@code yyyy-MM-dd HH:mm:ss}，按东八区格式化）。
 *
 * <p>{@code taskId} / {@code items[].workerId} 回的是图内全局 id，前缀取自当前场景配置的
 * {@code idPrefix}（service-dispatch 下是 {@code TK} / {@code WK}）。前缀跟着场景走，
 * 前端不要写死：写死会与 {@code /api/graph/graph} 返回的节点 id 脱节，拿它回查图查不到节点。
 */
public class MatchResponseVO {

    private String taskId;
    private String taskName;
    private String scorer;
    private String asOf;
    private List<MatchItemVO> items;

    public MatchResponseVO() {
    }

    public MatchResponseVO(String taskId, String taskName, String scorer, String asOf, List<MatchItemVO> items) {
        this.taskId = taskId;
        this.taskName = taskName;
        this.scorer = scorer;
        this.asOf = asOf;
        this.items = items;
    }

    public String getTaskId() {
        return taskId;
    }

    public void setTaskId(String taskId) {
        this.taskId = taskId;
    }

    public String getTaskName() {
        return taskName;
    }

    public void setTaskName(String taskName) {
        this.taskName = taskName;
    }

    public String getScorer() {
        return scorer;
    }

    public void setScorer(String scorer) {
        this.scorer = scorer;
    }

    public String getAsOf() {
        return asOf;
    }

    public void setAsOf(String asOf) {
        this.asOf = asOf;
    }

    public List<MatchItemVO> getItems() {
        return items;
    }

    public void setItems(List<MatchItemVO> items) {
        this.items = items;
    }
}
