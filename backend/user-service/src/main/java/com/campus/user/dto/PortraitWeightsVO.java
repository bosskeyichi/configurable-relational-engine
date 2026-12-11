package com.campus.user.dto;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 画像权重出参（API 契约 §2.9，项目负责人确认 Q-D2：权威源 Nacos 可热刷）。
 */
public class PortraitWeightsVO {

    private String source = "nacos";
    private String configKey = "campus.portrait.weights";
    private String version = "v1";
    private Map<String, Double> potential = new LinkedHashMap<>();
    private Map<String, Double> activity = new LinkedHashMap<>();
    private Map<String, Double> thresholds = new LinkedHashMap<>();
    private String appliedAt;

    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public String getConfigKey() { return configKey; }
    public void setConfigKey(String configKey) { this.configKey = configKey; }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public Map<String, Double> getPotential() { return potential; }
    public void setPotential(Map<String, Double> potential) { this.potential = potential; }
    public Map<String, Double> getActivity() { return activity; }
    public void setActivity(Map<String, Double> activity) { this.activity = activity; }
    public Map<String, Double> getThresholds() { return thresholds; }
    public void setThresholds(Map<String, Double> thresholds) { this.thresholds = thresholds; }
    public String getAppliedAt() { return appliedAt; }
    public void setAppliedAt(String appliedAt) { this.appliedAt = appliedAt; }
}
