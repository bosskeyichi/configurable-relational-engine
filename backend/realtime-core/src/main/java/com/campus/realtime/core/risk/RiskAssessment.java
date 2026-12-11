package com.campus.realtime.core.risk;

import java.util.List;

/**
 * 一次风险评估的完整结果。
 *
 * @param studentId   学号
 * @param riskScore   风险分 0–100；{@code assessable=false} 时为 null，而不是 0
 * @param riskLevel   HIGH / MEDIUM / LOW / UNKNOWN
 * @param assessable  是否具备评估条件（至少一个特征有值）
 * @param coverage    已观测特征占总权重的比例 0–1，用来表达这次评分有多可信
 * @param factors     贡献最大的前 N 个因子（按贡献降序），只含已观测特征
 * @param modelVersion 评分口径版本，便于回溯历史分数是用哪套权重算的
 * @param note        补充说明：为什么是规则而不是模型、缺失了哪些特征
 */
public record RiskAssessment(long studentId, Double riskScore, String riskLevel, boolean assessable,
                             double coverage, List<RiskFactor> factors, String modelVersion, String note) {

    /**
     * 无法评估时的结果。
     *
     * <p>风险分置 null 而不是 0：0 分会被读成「最安全」，而这正是缺数据时最容易犯的错——
     * 没画像的学生既不报警也不提示，等于把最需要关注的人静默放过。
     */
    public static RiskAssessment notAssessable(long studentId, String modelVersion, String note) {
        return new RiskAssessment(studentId, null, "UNKNOWN", false, 0d, List.of(), modelVersion, note);
    }
}
