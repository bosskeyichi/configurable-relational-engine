package com.campus.graph.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 跨场景只读联合查询入参（契约 §4.17）。
 *
 * <h3>跨场景 ≠ 跨租户</h3>
 * 这个接口能在一次请求里查多个<b>场景</b>（campus / service-dispatch / location-service），
 * 但始终限定在调用方所属的<b>一个租户</b>内。租户来自网关注入的 {@code X-Tenant-Id}，
 * 请求体里没有、也不接受任何租户字段——入参一旦能指定租户，越权就只差改一个字符串。
 *
 * <h3>为什么场景必须显式列出</h3>
 * 不接受"不传就查全部场景"：场景数量随部署增长，默认全查会让一次请求的扫描面
 * 随场景数线性放大，而调用方往往只需要其中两个。
 */
public class CrossSceneQueryRequest {

    /**
     * 要联合查询的场景 id 列表，1–{@value #MAX_SCENES} 个。
     *
     * <p>上限取 5 是"一个租户通常只启用少数几个场景"的经验值，同时也是性能护栏：
     * 每个场景都要解析类型目录并单独查询，场景数直接乘进耗时。
     */
    @NotEmpty(message = "sceneIds 不能为空")
    private List<String> sceneIds;

    /** 节点类型标签（在各自场景内解析，不同场景可有同名类型）。 */
    @NotBlank(message = "centerType 不能为空")
    private String centerType;

    @NotBlank(message = "centerId 不能为空")
    private String centerId;

    /** 1–2，默认 1；>2 由 Service 返回 10001。 */
    @Min(value = 0, message = "depth 不能为负")
    private Integer depth;

    /** 单场景返回上限，默认 200、≤500；超限收敛并在 stats 标记。 */
    @Min(value = 1, message = "limit 至少为 1")
    private Integer limit;

    /** 查询截止时刻，ISO-8601 带时区偏移；为空时查当前视图。 */
    private String asOf;

    /** 场景数量硬上限。 */
    public static final int MAX_SCENES = 5;

    public List<String> getSceneIds() {
        return sceneIds;
    }

    public void setSceneIds(List<String> sceneIds) {
        this.sceneIds = sceneIds;
    }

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
