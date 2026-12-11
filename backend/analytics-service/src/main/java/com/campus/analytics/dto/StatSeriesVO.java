package com.campus.analytics.dto;

import java.util.List;

/** 专项统计出参（docs/API契约.md §9.2）。x 为日期/周期标签，y 为指标值。 */
public class StatSeriesVO {

    private String metric;
    /**
     * 指标展示名（场景术语表）。
     *
     * <p>与 {@code metric} 分开而不是替换它：metric 是接口契约里的路径键，
     * 前端与既有调用方按它分支；展示名只用于渲染标题。合并成一个字段会让
     * 「改了展示名」变成「接口入参也变了」。
     */
    private String metricLabel;
    /** 展示名来源：scene（场景配置）或 key（回退原键）。 */
    private String labelSource;
    /** 场景配置是否不可用；true 时下面三个字段说明情况。 */
    private Boolean sceneDegraded;
    /** 不可用的形态：true 表示用的是上一次成功的旧值。 */
    private Boolean sceneStale;
    private String sceneDegradeReason;
    private List<Point> series;
    private String dataAsOf;

    public StatSeriesVO() {
    }

    public StatSeriesVO(String metric, List<Point> series, String dataAsOf) {
        this.metric = metric;
        this.series = series;
        this.dataAsOf = dataAsOf;
    }

    public static class Point {
        private String x;
        private long y;

        public Point() {
        }

        public Point(String x, long y) {
            this.x = x;
            this.y = y;
        }

        public String getX() {
            return x;
        }

        public void setX(String x) {
            this.x = x;
        }

        public long getY() {
            return y;
        }

        public void setY(long y) {
            this.y = y;
        }
    }

    public String getMetric() {
        return metric;
    }

    public void setMetric(String metric) {
        this.metric = metric;
    }

    public List<Point> getSeries() {
        return series;
    }

    public void setSeries(List<Point> series) {
        this.series = series;
    }

    public String getDataAsOf() {
        return dataAsOf;
    }

    public void setDataAsOf(String dataAsOf) {
        this.dataAsOf = dataAsOf;
    }

    public String getMetricLabel() {
        return metricLabel;
    }

    public void setMetricLabel(String metricLabel) {
        this.metricLabel = metricLabel;
    }

    public String getLabelSource() {
        return labelSource;
    }

    public void setLabelSource(String labelSource) {
        this.labelSource = labelSource;
    }

    public Boolean getSceneDegraded() {
        return sceneDegraded;
    }

    public void setSceneDegraded(Boolean sceneDegraded) {
        this.sceneDegraded = sceneDegraded;
    }

    public Boolean getSceneStale() {
        return sceneStale;
    }

    public void setSceneStale(Boolean sceneStale) {
        this.sceneStale = sceneStale;
    }

    public String getSceneDegradeReason() {
        return sceneDegradeReason;
    }

    public void setSceneDegradeReason(String sceneDegradeReason) {
        this.sceneDegradeReason = sceneDegradeReason;
    }
}
