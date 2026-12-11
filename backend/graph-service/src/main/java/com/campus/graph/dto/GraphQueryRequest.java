package com.campus.graph.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * 图查询入参（docs/API契约.md §4.1）。
 * depth/limit 上限校验放在 Service 层，以便返回 10001 业务码而不是 400。
 */
public class GraphQueryRequest {

    /**
     * 节点类型标签。
     *
     * <p>只校验非空，合法值交给 {@code GraphTypeCatalog} 判定：这里写死 campus 的五种类型，
     * 换场景后配置驱动的 Worker/Task/Requester 一律 400，与"换配置不改代码"直接冲突。
     * 查不到时由 Service 抛 40001 并列出当前场景的可选类型，比固定清单更可诊断。
     */
    @NotBlank(message = "centerType 不能为空")
    private String centerType;

    @NotBlank(message = "centerId 不能为空")
    private String centerId;

    /** 1-2，默认 1；&gt;2 由 Service 返回 10001 */
    @Min(value = 0, message = "depth 不能为负")
    @Max(value = 99, message = "depth 过大")
    private Integer depth;

    /** 默认 200，≤500；&gt;500 自动收敛到 500 并在 stats.truncated 标记 */
    @Min(value = 1, message = "limit 至少为 1")
    private Integer limit;

    /**
     * 查询截止时刻，ISO-8601 带时区偏移，如 {@code 2026-09-01T08:00:00+08:00}。
     *
     * <p>放在 DTO 里而不是 Controller 的独立参数：depth/limit 已经在这里校验，
     * asOf 单独挂在 Controller 上等于把入参校验劈成两处，缺一个校验点就多一处口径漂移。
     * 格式校验仍在 Service 做——它要返回 40001 业务码而不是 400。
     */
    private String asOf;

    public String getCenterType() {
        return centerType;
    }

    public void setCenterType(String centerType) {
        this.centerType = centerType;
    }

    public String getCenterId() {
        return centerId;
    }

    public void setCenterId(String centerId) {
        this.centerId = centerId;
    }

    public Integer getDepth() {
        return depth;
    }

    public void setDepth(Integer depth) {
        this.depth = depth;
    }

    public Integer getLimit() {
        return limit;
    }

    public void setLimit(Integer limit) {
        this.limit = limit;
    }

    public String getAsOf() {
        return asOf;
    }

    public void setAsOf(String asOf) {
        this.asOf = asOf;
    }
}
