package com.campus.ai.evidence;

import java.util.Locale;
import java.util.Map;

/**
 * 场景级检索策略（§104 E2-4：结构化走 NL2SQL / 文本密集场景开向量）。
 *
 * <h3>为什么按场景而不是全局开关</h3>
 * 校园场景里"这门课挂科多少人"是结构化问句，向量召回只会把一堆语义相近但数字不对的证据塞进上下文；
 * 而"和张三兴趣相似的同学"这类问句在结构化视图里没有对应列，只能靠语义。同一个开关不可能两种都对，
 * 所以策略跟着场景配置走，由 graph-service 的场景模型下发，本类只负责解析与兜底。
 *
 * <h3>为什么默认不开向量</h3>
 * 向量召回是"看起来合理但不保证正确"的路径：开错场景不会报错，只会给出错的答案。
 * 因此默认 {@link Strategy#STRUCTURED_ONLY}，要开必须在场景配置里显式写出来。
 */
public record RetrievalPolicy(
        Strategy strategy,
        int topK,
        double minScore) {

    public static final int DEFAULT_TOP_K = 8;
    /** 余弦相似度下限。低于此值的候选不进证据包：宁可少一条，不拿弱相关凑数。 */
    public static final double DEFAULT_MIN_SCORE = 0.35d;

    /** 召回形态。 */
    public enum Strategy {
        /** 只走结构化（NL2SQL / 规则校验），不碰向量。 */
        STRUCTURED_ONLY,
        /** 结构化打底 + 向量补召回。 */
        HYBRID,
        /** 只走向量。仅策略明确要求时使用。 */
        VECTOR_ONLY
    }

    public RetrievalPolicy {
        if (topK <= 0) {
            throw new IllegalArgumentException("topK 必须为正数：0 召回等于把向量能力关掉，应在策略里写 STRUCTURED_ONLY");
        }
        if (minScore < -1d || minScore > 1d) {
            throw new IllegalArgumentException("minScore 必须在 [-1,1]：余弦相似度的取值范围，写错会让阈值失去意义");
        }
    }

    /** 不带向量召回的策略。 */
    public static RetrievalPolicy structuredOnly() {
        return new RetrievalPolicy(Strategy.STRUCTURED_ONLY, 1, DEFAULT_MIN_SCORE);
    }

    /** 默认策略：不显式开向量就不开。 */
    public static RetrievalPolicy defaults() {
        return structuredOnly();
    }

    /** 该策略是否需要向量召回。 */
    public boolean usesVector() {
        return strategy != Strategy.STRUCTURED_ONLY;
    }

    /**
     * 从场景配置的扁平键值解析。
     *
     * <p>键：{@code retrieval.strategy} / {@code retrieval.topK} / {@code retrieval.minScore}。
     * 解析失败不抛异常而是回落默认并在 {@link #parseWithIssues} 里报告——场景配置是运维可改的，
     * 一个手误不该让整个问答服务起不来，但也不能静默当成"配对了"。
     */
    public static RetrievalPolicy parse(Map<String, String> config) {
        return parseWithIssues(config).policy();
    }

    /** 解析结果 + 问题清单，问题不吞掉。 */
    public record ParseResult(RetrievalPolicy policy, java.util.List<String> issues) {
    }

    public static ParseResult parseWithIssues(Map<String, String> config) {
        java.util.List<String> issues = new java.util.ArrayList<>();
        if (config == null || config.isEmpty()) {
            return new ParseResult(defaults(), issues);
        }
        Strategy strategy = Strategy.STRUCTURED_ONLY;
        String rawStrategy = config.get("retrieval.strategy");
        if (rawStrategy != null && !rawStrategy.isBlank()) {
            try {
                strategy = Strategy.valueOf(rawStrategy.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                issues.add("retrieval.strategy 取值非法: " + rawStrategy + "，已回落 STRUCTURED_ONLY");
            }
        }
        int topK = DEFAULT_TOP_K;
        String rawTopK = config.get("retrieval.topK");
        if (rawTopK != null && !rawTopK.isBlank()) {
            try {
                topK = Integer.parseInt(rawTopK.trim());
                if (topK <= 0) {
                    issues.add("retrieval.topK 必须为正数: " + rawTopK + "，已回落 " + DEFAULT_TOP_K);
                    topK = DEFAULT_TOP_K;
                }
            } catch (NumberFormatException e) {
                issues.add("retrieval.topK 不是整数: " + rawTopK + "，已回落 " + DEFAULT_TOP_K);
            }
        }
        double minScore = DEFAULT_MIN_SCORE;
        String rawMin = config.get("retrieval.minScore");
        if (rawMin != null && !rawMin.isBlank()) {
            try {
                minScore = Double.parseDouble(rawMin.trim());
                if (minScore < -1d || minScore > 1d) {
                    issues.add("retrieval.minScore 越界: " + rawMin + "，已回落 " + DEFAULT_MIN_SCORE);
                    minScore = DEFAULT_MIN_SCORE;
                }
            } catch (NumberFormatException e) {
                issues.add("retrieval.minScore 不是数字: " + rawMin + "，已回落 " + DEFAULT_MIN_SCORE);
            }
        }
        return new ParseResult(new RetrievalPolicy(strategy, topK, minScore), issues);
    }
}
