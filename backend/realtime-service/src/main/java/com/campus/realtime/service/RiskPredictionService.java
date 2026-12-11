package com.campus.realtime.service;

import com.campus.realtime.core.risk.ExplainableRiskScorer;
import com.campus.realtime.core.risk.RiskAssessment;
import com.campus.realtime.core.risk.RiskFeatureSet;
import com.campus.realtime.core.risk.RiskModelConfig;
import com.campus.realtime.repository.PortraitFeatureDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 可解释风险预测：取画像特征 → 规则评分 → 返回风险分与前 N 个贡献因子。
 *
 * <p>为什么不训练模型：训练需要「特征 + 是否真的出过事」的标注样本。
 * 本机实测画像宽表 {@code student_portrait} 只有 2 行、{@code warning_event} 0 行，
 * 任何在这上面训练出来的 AUC 都是噪声。评分口径改用人工先验权重，
 * 依据与取舍写在 docs/第十六轮可解释风险预测报告.md。
 *
 * <p>规则兜底保留：本服务原有的「连续 N 天低消费」阈值告警不因本功能下线或改变，
 * 风险分是<b>额外</b>的一层可解释排序信号，不是替代品。
 */
@Service
public class RiskPredictionService {

    private static final Logger log = LoggerFactory.getLogger(RiskPredictionService.class);

    private final PortraitFeatureDao portraitFeatureDao;

    public RiskPredictionService(PortraitFeatureDao portraitFeatureDao) {
        this.portraitFeatureDao = portraitFeatureDao;
    }

    /**
     * 评估单个学生的风险。
     *
     * <p>三种结果必须区分开：
     * <ul>
     *   <li>画像存在且至少一个特征有值 → 正常给分；</li>
     *   <li>画像存在但特征全空 → {@code assessable=false}，note 说明原因；</li>
     *   <li>查不到画像 / 画像库不可用 → 同样 {@code assessable=false}，
     *       但 note 指出是「没有画像记录」而不是「有记录没数据」——两者的处置动作不同。</li>
     * </ul>
     */
    public RiskAssessment assess(long studentId) {
        Optional<RiskFeatureSet> features = portraitFeatureDao.load(studentId);
        if (features.isEmpty()) {
            log.info("风险评估缺画像 studentId={}", studentId);
            return RiskAssessment.notAssessable(studentId, RiskModelConfig.MODEL_VERSION,
                    "未查到该学生的画像记录（或画像库不可用），无法给出风险分；请先确认画像宽表已生成");
        }
        return ExplainableRiskScorer.assess(features.get());
    }
}
