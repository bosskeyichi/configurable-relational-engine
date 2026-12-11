package com.campus.graph.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 图节点。id 为全局 id（如 {@code S:20210001}），便于 G6 直接消费（API §4.1）。
 */
public class GraphNode {

    private String id;
    private String label;
    private String name;
    private Map<String, Object> props = new LinkedHashMap<>();

    public GraphNode() {
    }

    public GraphNode(String id, String label, String name) {
        this.id = id;
        this.label = label;
        this.name = name;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Map<String, Object> getProps() {
        return props;
    }

    public void setProps(Map<String, Object> props) {
        this.props = props == null ? new LinkedHashMap<>() : props;
    }

    public GraphNode prop(String key, Object value) {
        if (value != null) {
            this.props.put(key, value);
        }
        return this;
    }
}
