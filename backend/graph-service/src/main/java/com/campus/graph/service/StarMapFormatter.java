package com.campus.graph.service;

import com.campus.graph.domain.GraphEdge;
import com.campus.graph.domain.GraphNode;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphView;
import com.campus.graph.engine.GraphSceneTypes;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 3D 星图渲染派生（docs/图谱3D接口适配方案.md）。
 *
 * <p>为什么单开一段而不是复用 {@link G6Formatter}：G6 的 style 是浅色底上的六色与像素尺寸，
 * 星图要的是深色域类型色、世界单位尺寸与三维坐标。混在一段里，改星图就会改到 2D 视图。
 *
 * <p>口径约束：本类只读 {@link GraphView}，不查存储、不按时间筛边、不碰租户前缀。
 * asOf 过滤在 {@code GraphQueryService} 与存储层已经做完，这里派生出的节点边数量必须与之一致。
 */
@Component
public class StarMapFormatter {

    /** 设计规范 6.3 的深色域类型色。键与图标签一致，换场景后未登记的类型走中性灰。 */
    private static final Map<String, String> DARK_COLORS = Map.of(
            "Student", "#8fd8ff",
            "Course", "#4ade9c",
            "Club", "#f2b04a",
            "Teacher", "#f27d6a",
            "Dept", "#b48cff",
            "Dorm", "#9aa5b5"
    );

    private static final String FALLBACK_COLOR = "#8395a7";

    /** 环带半径（世界单位）。与设计规范 6.2 的尘埃层内外环一致。 */
    private static final double[] RING_RADIUS = {120d, 220d, 320d};
    /** 环带扁率：y 方向压到 0.42，视觉上才像盘而不是球。 */
    private static final double FLATTEN = 0.42;
    /** 环带内的高度扰动相对量。 */
    private static final double RING_HEIGHT_JITTER = 0.16;

    private static final double MIN_SIZE = 3.0d;
    private static final double MAX_SIZE = 6.0d;

    private final GraphSceneTypes sceneTypes;

    public StarMapFormatter() {
        this(null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public StarMapFormatter(GraphSceneTypes sceneTypes) {
        this.sceneTypes = sceneTypes;
    }

    /** 转成 render 段，按默认分层（类型）。空图返回空数组，不抛异常。 */
    public Map<String, Object> toRender(GraphView view) {
        return toRender(view, StarMapLayout.byType());
    }

    /**
     * 转成 render 段，分层方式由 {@code layout} 决定。
     *
     * <p>分层只影响"节点进哪一带"；带内怎么摆（id 字典序分槽、层号乘黄金角起角、
     * id 的 FNV-1a 高度扰动）与改造前逐字一致，同一份数据两次渲染仍逐位相同。
     */
    public Map<String, Object> toRender(GraphView view, StarMapLayout layout) {
        List<GraphNode> nodes = view.getNodes() == null ? List.of() : view.getNodes();
        List<GraphEdge> edges = view.getEdges() == null ? List.of() : view.getEdges();

        Map<String, Integer> degree = degreeOf(nodes, edges);
        Map<String, Integer> ringOf = ringOf(nodes, degree, layout == null ? StarMapLayout.byType() : layout);
        Map<String, Map<String, Object>> positionOf = positionOf(nodes, ringOf);

        List<Map<String, Object>> renderNodes = new ArrayList<>();
        for (GraphNode n : nodes) {
            String type = n.getLabel();
            int deg = degree.getOrDefault(n.getId(), 0);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", n.getId());
            item.put("type", type);
            item.put("color", colorOf(type));
            item.put("size", sizeOf(deg, ringOf.get(n.getId())));
            item.put("degree", deg);
            item.put("pagerank", pagerankOf(n));
            item.put("ring", ringOf.getOrDefault(n.getId(), -1));
            item.put("position", positionOf.getOrDefault(n.getId(), zeroPosition()));
            renderNodes.add(item);
        }

        List<Map<String, Object>> renderEdges = new ArrayList<>();
        for (GraphEdge e : edges) {
            String sourceType = labelOf(nodes, e.getSource());
            int deg = Math.max(degree.getOrDefault(e.getSource(), 0), degree.getOrDefault(e.getTarget(), 0));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", e.getId());
            item.put("source", e.getSource());
            item.put("target", e.getTarget());
            item.put("type", e.getType());
            item.put("color", colorOf(sourceType));
            item.put("opacity", opacityOf(deg));
            renderEdges.add(item);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", 1);
        out.put("nodes", renderNodes);
        out.put("edges", renderEdges);
        return out;
    }

    private String labelOf(List<GraphNode> nodes, String id) {
        for (GraphNode n : nodes) {
            if (n.getId() != null && n.getId().equals(id)) {
                return n.getLabel();
            }
        }
        return null;
    }

    /** 子图内度数：自环计 2，与图论惯例一致；不在子图内的端点不计。 */
    private Map<String, Integer> degreeOf(List<GraphNode> nodes, List<GraphEdge> edges) {
        Map<String, Integer> degree = new LinkedHashMap<>();
        for (GraphNode n : nodes) {
            degree.put(n.getId(), 0);
        }
        for (GraphEdge e : edges) {
            String s = e.getSource();
            String t = e.getTarget();
            if (degree.containsKey(s)) {
                degree.merge(s, s.equals(t) ? 2 : 1, Integer::sum);
            }
            if (!s.equals(t) && degree.containsKey(t)) {
                degree.merge(t, 1, Integer::sum);
            }
        }
        return degree;
    }

    /**
     * 环带分配：中心节点给 -1，其余按类型分带。
     *
     * <p>中心取度数最大的节点：调用方传进来的子图就是以它为中心展开的，
     * 用度数判定避免再往 {@link GraphView} 里塞一个 center 字段。
     * 类型顺序取目录顺序而非哈希序，保证同一份配置下带号稳定。
     */
    private Map<String, Integer> ringOf(List<GraphNode> nodes, Map<String, Integer> degree,
                                        StarMapLayout layout) {
        Map<String, Integer> ring = new LinkedHashMap<>();
        if (nodes.isEmpty()) {
            return ring;
        }
        // 中心取度数最大者：调用方传进来的子图就是以它为中心展开的。
        // 度数相同时按 id 字典序取小的，保证同一数据集两次结果一致。
        String centerId = null;
        int bestDegree = -1;
        for (GraphNode n : nodes) {
            int d = degree.getOrDefault(n.getId(), 0);
            if (d > bestDegree || (d == bestDegree && centerId != null
                    && n.getId() != null && n.getId().compareTo(centerId) < 0)) {
                bestDegree = d;
                centerId = n.getId();
            }
        }
        GraphTypeCatalog catalog = sceneTypes == null ? GraphTypeCatalog.ofEnums() : sceneTypes.catalog();
        // 层号顺序：
        // · TYPE 模式取类型目录顺序（与改造前逐字一致）；
        // · SEMANTIC 模式取该子图实际出现的簇标签字典序。
        // 语义簇不能追加到类型目录后面：目录有 6 个类型，簇的索引会从 6 起，
        // 而环带只有 3 条（设计规范 6.2），一 min() 就全挤在最外带，"语义分层"等于没做。
        // 簇与类型本就不是同一个索引空间，各排各的才对。
        List<String> typeOrder = layout.mode() == StarMapLayout.Mode.SEMANTIC
                ? new ArrayList<>(StarMapLayout.orderedLayers(
                        nodes.stream().map(n -> layout.layerKeyOf(n.getId(), n.getLabel())).toList()))
                : new ArrayList<>(catalog.labels());
        for (GraphNode n : nodes) {
            String label = layout.layerKeyOf(n.getId(), n.getLabel());
            int idx = typeOrder.indexOf(label);
            if (idx < 0) {
                typeOrder.add(label);
                idx = typeOrder.size() - 1;
            }
            // 环带只有三条（设计规范 6.2 的 120/220/320）。类型多于三条时，
            // 排在后面的类型共用最外带——多加环会让带半径脱离视觉规范。
            ring.put(n.getId(), Math.min(idx, RING_RADIUS.length - 1));
        }
        ring.put(centerId, -1);
        return ring;
    }

    /**
     * 坐标：由 id 稳定哈希定角、按 id 字典序分配槽位。
     *
     * <p>设计规范 6.4 要求"同一数据集两次进入布局一致"。因此这里不能依赖
     * {@code HashMap} 遍历序（不同 JVM 版本会变），也不能用随机数：
     * 先把同带节点按 id 排序，再按排序位次均分角度，槽位间距固定为 2π/N。
     */
    private Map<String, Map<String, Object>> positionOf(List<GraphNode> nodes, Map<String, Integer> ringOf) {
        Map<String, Map<String, Object>> positions = new LinkedHashMap<>();
        Map<Integer, List<String>> byRing = new LinkedHashMap<>();
        for (GraphNode n : nodes) {
            int r = ringOf.getOrDefault(n.getId(), -1);
            if (r < 0) {
                continue;
            }
            byRing.computeIfAbsent(r, k -> new ArrayList<>()).add(n.getId());
        }
        for (GraphNode n : nodes) {
            if (ringOf.getOrDefault(n.getId(), -1) < 0) {
                positions.put(n.getId(), zeroPosition());
            }
        }
        for (Map.Entry<Integer, List<String>> entry : byRing.entrySet()) {
            int ring = entry.getKey();
            List<String> ids = new ArrayList<>(entry.getValue());
            ids.sort(Comparator.naturalOrder());
            double radius = RING_RADIUS[Math.min(ring, RING_RADIUS.length - 1)];
            double slot = 2 * Math.PI / ids.size();
            // 起角按带号取黄金角：整带统一偏移，带内相邻节点的夹角才严格等于槽距。
            // 若每个节点各用自己的哈希偏移，两节点角差可能压缩到远小于槽距，节点就重叠了。
            double baseAngle = ring * 2.399963229728653d;
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                double angle = baseAngle + i * slot;
                double jitter = (hash32(id + ":y") / (double) 0xFFFFFFFFL) * 2 - 1;
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("x", round(radius * Math.cos(angle)));
                p.put("y", round(jitter * radius * FLATTEN * RING_HEIGHT_JITTER));
                p.put("z", round(radius * Math.sin(angle)));
                positions.put(id, p);
            }
        }
        return positions;
    }

    private static double round(double v) {
        return Math.round(v * 1000d) / 1000d;
    }

    /** FNV-1a 32 位：跨 JVM 稳定，不受 String.hashCode 实现变更影响。 */
    static long hash32(String text) {
        long hash = 0x811c9dc5L;
        for (int i = 0; i < text.length(); i++) {
            hash ^= text.charAt(i);
            hash = (hash * 0x01000193L) & 0xFFFFFFFFL;
        }
        return hash;
    }

    private static Map<String, Object> zeroPosition() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("x", 0d);
        p.put("y", 0d);
        p.put("z", 0d);
        return p;
    }

    private String colorOf(String type) {
        if (type == null) {
            return FALLBACK_COLOR;
        }
        return DARK_COLORS.getOrDefault(type, FALLBACK_COLOR);
    }

    /** 尺寸度数加权：0 度取下限，9 度及以上取上限，中间线性。 */
    private double sizeOf(int degree, Integer ring) {
        double size = MIN_SIZE + Math.min(3.0d, degree * 0.35d);
        // 中心节点恒取上限：它是视觉核心，亮度与半径都不该随度数抖
        if (ring != null && ring < 0) {
            return MAX_SIZE;
        }
        return Math.round(size * 100d) / 100d;
    }

    /** 边透明三档：按重要度（两端较大度数）分级，避免所有线一个颜色糊成一片。 */
    private double opacityOf(int degree) {
        if (degree >= 8) {
            return 0.30d;
        }
        if (degree >= 3) {
            return 0.20d;
        }
        return 0.12d;
    }

    private double pagerankOf(GraphNode n) {
        Object v = n.getProps() == null ? null : n.getProps().get("pagerank");
        return v instanceof Number num ? num.doubleValue() : 0d;
    }
}
