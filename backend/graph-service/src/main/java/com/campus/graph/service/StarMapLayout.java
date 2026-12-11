package com.campus.graph.service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 3D 星图的分层选项（§104 E2-4 附加②）。
 *
 * <h3>为什么不把"分层方式"做成 StarMapFormatter 的构造参数</h3>
 * 场景可配置意味着同一个进程里两种分层都要能出（切场景就切分层）。
 * 做成构造参数的话，切分层就得重建 formatter，而 formatter 是单例组件，
 * 重建会把并发的渲染请求打到一半实例上。做成每次调用的入参，切换是纯函数行为，没有中间态。
 *
 * <h3>关于"保持 FNV-1a 确定性"</h3>
 * 分层的输入端（哪个节点进哪一层）可以按类型也可以按语义簇，但"层内怎么摆"这条路径
 * <b>一个字都不改</b>：仍按 id 字典序分配槽位、起角仍取层号乘黄金角、高度扰动仍取 id 的 FNV-1a。
 * 只有换层会改坐标；同一份数据两次渲染仍然逐位一致，幻影与堆叠的防线不动。
 */
public record StarMapLayout(Mode mode, Map<String, String> clusterOf) {

    /** 分层依据。默认按类型——刚验证过全绿的那条路径，不该因为新增能力被顺手换掉。 */
    public enum Mode {
        /** 按图类型分带（现状，默认）。 */
        TYPE,
        /** 按语义簇分带（新增，需显式开启）。 */
        SEMANTIC
    }

    public StarMapLayout {
        if (mode == null) {
            throw new IllegalArgumentException("分层方式不能为空：空值会让调用方以为拿到了默认行为，实际是未定义");
        }
        clusterOf = clusterOf == null ? Map.of() : Map.copyOf(clusterOf);
    }

    /** 默认分层：按类型，与改造前完全等价。 */
    public static StarMapLayout byType() {
        return new StarMapLayout(Mode.TYPE, Map.of());
    }

    /** 语义分层。{@code clusterOf} 是 nodeId → 语义簇标签。 */
    public static StarMapLayout bySemantic(Map<String, String> clusterOf) {
        return new StarMapLayout(Mode.SEMANTIC, clusterOf);
    }

    /** 从场景配置解析：{@code star.layout=SEMANTIC|TYPE}。写错回落 TYPE 并返回原因，不静默。 */
    public static ParseResult parse(Map<String, String> config, Map<String, String> clusterOf) {
        if (config == null || config.isEmpty()) {
            return new ParseResult(byType(), null);
        }
        String raw = config.get("star.layout");
        if (raw == null || raw.isBlank()) {
            return new ParseResult(byType(), null);
        }
        String v = raw.trim().toUpperCase(java.util.Locale.ROOT);
        if ("SEMANTIC".equals(v)) {
            // 没给簇标签就退回类型分层：空簇表会让所有节点挤在同一带，那不是"语义分层"，是叠成一坨。
            if (clusterOf == null || clusterOf.isEmpty()) {
                return new ParseResult(byType(), "star.layout=SEMANTIC 但未提供语义簇，已回落 TYPE");
            }
            return new ParseResult(bySemantic(clusterOf), null);
        }
        if ("TYPE".equals(v)) {
            return new ParseResult(byType(), null);
        }
        return new ParseResult(byType(), "star.layout 取值非法: " + raw + "，已回落 TYPE");
    }

    /** 解析结果 + 回落原因。 */
    public record ParseResult(StarMapLayout layout, String fallbackReason) {
        public boolean degraded() {
            return fallbackReason != null;
        }
    }

    /**
     * 某个节点归属的层键。
     *
     * <p>语义模式下查不到簇标签时按类型回落，而不是塞进"其他"：
     * 塞进"其他"会把真的没有语义向量的节点和语义计算失败的节点混在一起，
     * 前者是正常的、后者是故障，混了就分辨不出来。
     */
    public String layerKeyOf(String nodeId, String nodeType) {
        if (mode == Mode.SEMANTIC) {
            String cluster = clusterOf.get(nodeId);
            if (cluster != null && !cluster.isBlank()) {
                return cluster;
            }
        }
        return nodeType;
    }

    /** 层键的稳定排序：字典序，保证同一份簇表两次渲染层号一致。 */
    public static java.util.List<String> orderedLayers(java.util.Collection<String> keys) {
        java.util.TreeSet<String> set = new java.util.TreeSet<>();
        for (String k : keys) {
            set.add(k == null ? "" : k);
        }
        return new java.util.ArrayList<>(set);
    }

    /** 供诊断：层键 → 层号。 */
    public Map<String, Integer> layerIndex() {
        Map<String, Integer> out = new LinkedHashMap<>();
        int i = 0;
        for (String k : orderedLayers(clusterOf.values())) {
            out.put(k, i++);
        }
        return out;
    }
}
