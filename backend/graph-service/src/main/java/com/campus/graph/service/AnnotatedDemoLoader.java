package com.campus.graph.service;

import com.campus.graph.engine.SceneModel;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 标注演示数据加载器：把 config/engine/demo/<scene>-annotated.demo.json 转成可灌图的 GraphDataset。
 *
 * <h3>为什么需要它</h3>
 * {@link SceneDemoGenerator} 生成的是「结构真实、数值随机」的数据：
 * 关系随机连、排班随机排，于是企业协作页算出的密度恒为 0、医院冲突页恒报 0 条冲突。
 * 页面不是坏了，是数据里本来就没有可算的结构。
 * 标注数据把「哪些人真的在一个项目里、哪几天真的撞班」显式写死，
 * 页面才有可验证的输出（密度 1.0 / 0.667 / 单人项目 null、冲突 4 条 + 干净对照）。
 *
 * <h3>边界</h3>
 * 只读不写；文件不存在时明确报错，不静默回落到随机生成——
 * 那会让「标注数据没生效」看起来像「数据就是这样」。
 */
public class AnnotatedDemoLoader {

    private static final Logger log = LoggerFactory.getLogger(AnnotatedDemoLoader.class);

    private final Path demoDir;
    private final ObjectMapper mapper = new ObjectMapper();

    public AnnotatedDemoLoader(Path demoDir) {
        this.demoDir = demoDir;
    }

    /** 该场景是否有标注数据。 */
    public boolean has(String sceneId) {
        return fileOf(sceneId) != null;
    }

    /**
     * 找标注文件：文件名以场景 id 开头且含 annotated 即匹配。
     *
     * <p>为什么不用「sceneId + "-annotated.demo.json"」这种精确拼法：
     * 既有语料叫 trajectory-annotated.demo.json、新增的叫 enterprise-collab-annotated.demo.json，
     * 场景 id 与文件名的对应关系是「前缀 + 主题 + annotated」，不是一一拼接。
     * 精确拼法会让所有既有语料都匹配不上，等于把约定改成只有新文件符合。
     */
    private Path fileOf(String sceneId) {
        if (!Files.isDirectory(demoDir)) {
            return null;
        }
        try (var files = Files.list(demoDir)) {
            return files
                    .filter(p -> {
                        String n = p.getFileName().toString();
                        return n.startsWith(sceneId) && n.contains("annotated") && n.endsWith(".json");
                    })
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 读标注数据并转成 GraphDataset。
     *
     * @throws IllegalStateException 文件不存在或结构不合法
     */
    public GraphDataset load(SceneModel model) {
        Path file = fileOf(model.sceneId());
        if (file == null) {
            throw new IllegalStateException("场景 " + model.sceneId()
                    + " 没有标注演示数据（期望 demo/ 下存在以 " + model.sceneId() + " 开头且含 annotated 的 json）");
        }
        JsonNode root;
        try {
            root = mapper.readTree(Files.readString(file));
        } catch (IOException e) {
            throw new IllegalStateException("标注演示数据读取失败：" + e.getMessage(), e);
        }

        /* 实体 key → graphLabel / idPrefix 全从场景配置取，
         * 与 SceneDemoGenerator 同一口径：代码里不出现任何业务域字面量。 */
        Map<String, SceneModel.EntityTypeDef> byKey = new LinkedHashMap<>();
        for (SceneModel.EntityTypeDef def : model.entities()) {
            byKey.put(def.key(), def);
        }

        GraphDataset ds = new GraphDataset();
        Map<String, List<GraphDataset.NodeRow>> nodesByLabel = new LinkedHashMap<>();
        Map<String, String> prefixes = new LinkedHashMap<>();

        for (JsonNode e : root.path("entities")) {
            String key = e.path("type").asText();
            SceneModel.EntityTypeDef def = byKey.get(key);
            if (def == null) {
                throw new IllegalStateException("标注数据引用了场景未声明的实体类型：" + key);
            }
            Map<String, Object> props = new LinkedHashMap<>();
            // 业务主键字段名按场景配置取；标注数据里的 id 就是业务主键值
            String keyField = (def.businessKey() == null || def.businessKey().isEmpty())
                    ? "id" : def.businessKey().get(0);
            props.put(keyField, e.path("id").asText());
            if (e.hasNonNull("name")) {
                props.put("name", e.path("name").asText());
            }
            JsonNode attrs = e.path("attributes");
            attrs.fields().forEachRemaining(a -> {
                JsonNode v = a.getValue();
                if (v.isNumber()) {
                    props.put(a.getKey(), v.numberValue());
                } else if (v.isBoolean()) {
                    props.put(a.getKey(), v.booleanValue());
                } else if (v.isArray()) {
                    /* 数组要原样保留：排班挂在 doctor.shifts 上（场景包没有独立的 shift 实体），
                     * 压成字符串会让页面读不到明细，只能看到「排班记录 0 条」。 */
                    List<Object> list = new ArrayList<>();
                    for (JsonNode item : v) {
                        list.add(item.isObject() ? mapper.convertValue(item, Map.class) : item.asText());
                    }
                    props.put(a.getKey(), list);
                } else if (!v.isNull()) {
                    props.put(a.getKey(), v.asText());
                }
            });

            GraphDataset.NodeRow row = new GraphDataset.NodeRow();
            row.setId(e.path("id").asText());
            row.setProps(props);
            nodesByLabel.computeIfAbsent(def.graphLabel(), k -> new ArrayList<>()).add(row);
            prefixes.put(def.graphLabel(), def.idPrefix());
        }

        List<GraphDataset.GenericEdge> edges = new ArrayList<>();
        for (JsonNode r : root.path("relations")) {
            String rel = r.path("type").asText();
            JsonNode from = r.path("from");
            JsonNode to = r.path("to");
            String fromKey = from.path("type").asText();
            String toKey = to.path("type").asText();
            SceneModel.EntityTypeDef fromDef = byKey.get(fromKey);
            SceneModel.EntityTypeDef toDef = byKey.get(toKey);
            if (fromDef == null || toDef == null) {
                throw new IllegalStateException("标注数据的关系 " + rel + " 引用了未声明的实体类型");
            }
            GraphDataset.GenericEdge edge = new GraphDataset.GenericEdge();
            edge.setFromLabel(fromDef.graphLabel());
            edge.setFromId(from.path("id").asText());
            edge.setRelation(rel);
            edge.setToLabel(toDef.graphLabel());
            edge.setToId(to.path("id").asText());
            if (r.hasNonNull("validFrom")) {
                edge.setValidFrom(r.path("validFrom").asText());
            }
            edges.add(edge);
        }

        ds.setGenericNodes(nodesByLabel);
        ds.setGenericIdPrefixes(prefixes);
        ds.setGenericEdges(edges);
        log.info("标注演示数据已加载 scene={} 实体 {} 个 / 关系 {} 条（文件 {}）",
                model.sceneId(), nodesByLabel.values().stream().mapToInt(List::size).sum(),
                edges.size(), file.getFileName());
        return ds;
    }
}
