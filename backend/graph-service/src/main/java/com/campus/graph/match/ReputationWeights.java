package com.campus.graph.match;

/**
 * 信誉传播的口径常量——与 {@link MatchWeights} 分开，因为两者换版本的节奏不同：
 * 匹配权重调一次影响所有候选排序，信誉只影响信誉榜。
 *
 * <p>换任何一个值都要同时换 {@link #SCORER}，前端据此判断口径版本，不跨版本比分数。
 * 口径见 docs/第四轮设计与候选落实.md §1.4。
 */
public final class ReputationWeights {

    /** 评分器标识。换参数必须换这个值。 */
    public static final String SCORER = "reputation-pagerank-v1";

    /**
     * 冷启动先验。刻意复用 {@link MatchWeights#NEUTRAL}：同一套"缺数据取中性值"的理由，
     * 记 0 会把"还没数据"和"信誉极差"压成同一个结果。
     */
    public static final double PRIOR = MatchWeights.NEUTRAL;

    /**
     * 证据饱和阈值：{@code alpha = min(1, evidenceCount / EVIDENCE_SATURATION)}。
     *
     * <p>3 是经验值，没有标注数据支撑，含义是"三条独立履约能初步看出一个人靠不靠谱"。
     * 属于设计 §5 K-02 已登记的待确认项，不在这里自行改动。
     */
    public static final double EVIDENCE_SATURATION = 3.0;

    /** 证据数低于该值算冷启动，前端据此提示"样本不足"，避免把 0.5 当成真实评价。 */
    public static final int COLD_START_THRESHOLD = 3;

    public static final int DEFAULT_TOP = 20;
    public static final int MAX_TOP = 200;

    private ReputationWeights() {
    }
}
