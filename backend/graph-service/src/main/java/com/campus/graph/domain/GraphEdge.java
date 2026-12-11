package com.campus.graph.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 图边，source/target 均为全局 id。
 */
public class GraphEdge {

    private String id;
    private String source;
    private String target;
    private String type;
    private Map<String, Object> props = new LinkedHashMap<>();

    public GraphEdge() {
    }

    public GraphEdge(String id, String source, String target, String type) {
        this.id = id;
        this.source = source;
        this.target = target;
        this.type = type;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getTarget() {
        return target;
    }

    public void setTarget(String target) {
        this.target = target;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public Map<String, Object> getProps() {
        return props;
    }

    public void setProps(Map<String, Object> props) {
        this.props = props == null ? new LinkedHashMap<>() : props;
    }

    public GraphEdge prop(String key, Object value) {
        if (value != null) {
            this.props.put(key, value);
        }
        return this;
    }
}
