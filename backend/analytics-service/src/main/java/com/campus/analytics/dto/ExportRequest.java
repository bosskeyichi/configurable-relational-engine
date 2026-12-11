package com.campus.analytics.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.Map;

/**
 * 导出请求（docs/API契约.md §9.3）。
 * reportType / format 为白名单枚举，用正则约束在入参处拦截，避免落到 service 才发现非法值。
 */
public class ExportRequest {

    @NotBlank(message = "reportType 不能为空")
    @Pattern(regexp = "STUDENT_PORTRAIT|WARNING_LIST|COURSE_RANK|DEPT_STATS",
            message = "reportType 不在白名单内")
    private String reportType;

    @NotBlank(message = "format 不能为空")
    @Pattern(regexp = "XLSX|PDF", message = "format 只支持 XLSX 或 PDF")
    private String format;

    /** 过滤条件：deptId / classId / from / to 等，透传给数据来源。 */
    private Map<String, Object> params;

    /** 不传按同步处理；数据量超过 5 万行时服务端强制异步（ADR-04）。 */
    private Boolean async;

    public String getReportType() {
        return reportType;
    }

    public void setReportType(String reportType) {
        this.reportType = reportType;
    }

    public String getFormat() {
        return format;
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public Map<String, Object> getParams() {
        return params;
    }

    public void setParams(Map<String, Object> params) {
        this.params = params;
    }

    public Boolean getAsync() {
        return async;
    }

    public void setAsync(Boolean async) {
        this.async = async;
    }
}
