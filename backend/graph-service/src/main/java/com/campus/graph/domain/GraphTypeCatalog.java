package com.campus.graph.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 当前生效的类型目录：把"图里有哪些节点/关系类型"从枚举里搬到一个可替换的清单。
 *
 * <p>存储层遍历类型（全量快照、清理、标签推断）时需要这份清单。campus 场景下它
 * 由枚举生成，配置驱动场景下由场景配置生成，两者行为一致。
 *
 * <p>只读：热切换时整体替换实例，不在原实例上增删，避免并发遍历读到半个目录。
 */
public final class GraphTypeCatalog {

    private final String sceneId;
    private final Map<String, GraphTypeRef> byLabel = new LinkedHashMap<>();
    private final Map<String, RelationTypeRef> relations = new LinkedHashMap<>();
    /** 大小写不敏感索引：历史接口传的是 "student" 这类小写类别，配置里写的是图标签 Student */
    private final Map<String, GraphTypeRef> byLabelLower = new LinkedHashMap<>();
    private final Map<String, RelationTypeRef> relationsLower = new LinkedHashMap<>();

    public GraphTypeCatalog(String sceneId, List<GraphTypeRef> types, List<RelationTypeRef> relationTypes) {
        this.sceneId = sceneId;
        for (GraphTypeRef t : types) {
            byLabel.put(t.getLabel(), t);
            byLabelLower.put(t.getLabel().toLowerCase(java.util.Locale.ROOT), t);
        }
        for (RelationTypeRef r : relationTypes) {
            relations.put(r.key(), r);
            relationsLower.put(r.key().toLowerCase(java.util.Locale.ROOT), r);
        }
    }

    /** campus 默认目录：直接用枚举，保证原有行为一个字节都不变。 */
    public static GraphTypeCatalog ofEnums() {
        List<GraphTypeRef> types = new ArrayList<>(List.of(NodeType.values()));
        List<RelationTypeRef> rels = new ArrayList<>(List.of(RelationType.values()));
        return new GraphTypeCatalog("campus", types, rels);
    }

    public String sceneId() {
        return sceneId;
    }

    public List<GraphTypeRef> types() {
        return List.copyOf(byLabel.values());
    }

    public List<RelationTypeRef> relationTypes() {
        return List.copyOf(relations.values());
    }

    public Optional<GraphTypeRef> byLabel(String label) {
        if (label == null) {
            return Optional.empty();
        }
        GraphTypeRef exact = byLabel.get(label);
        if (exact != null) {
            return Optional.of(exact);
        }
        return Optional.ofNullable(byLabelLower.get(label.trim().toLowerCase(java.util.Locale.ROOT)));
    }

    public Optional<RelationTypeRef> relation(String key) {
        if (key == null) {
            return Optional.empty();
        }
        RelationTypeRef exact = relations.get(key);
        if (exact != null) {
            return Optional.of(exact);
        }
        return Optional.ofNullable(relationsLower.get(key.trim().toLowerCase(java.util.Locale.ROOT)));
    }

    public List<String> labels() {
        return List.copyOf(byLabel.keySet());
    }

    public List<String> relationKeys() {
        return List.copyOf(relations.keySet());
    }
}
