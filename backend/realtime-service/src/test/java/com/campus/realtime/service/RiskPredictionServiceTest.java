package com.campus.realtime.service;

import com.campus.realtime.core.risk.RiskAssessment;
import com.campus.realtime.core.risk.RiskFactor;
import com.campus.realtime.core.risk.RiskFeatureSet;
import com.campus.realtime.repository.PortraitFeatureDao;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 风险预测服务：画像取数 → 评分 → 三种结果的分支。
 *
 * <p>重点在「查不到画像」与「有画像但特征全空」必须给出不同的 note：
 * 前者是数据链路没跑，后者是采集缺失，处置动作不同。
 */
class RiskPredictionServiceTest {

    private static final long SID = 20210001L;

    private static RiskPredictionService withDao(Optional<RiskFeatureSet> result) {
        PortraitFeatureDao dao = mock(PortraitFeatureDao.class);
        when(dao.load(anyLong())).thenReturn(result);
        return new RiskPredictionService(dao);
    }

    @Test
    @DisplayName("无画像记录：不给分、标 UNKNOWN，note 指向画像宽表未生成")
    void noPortraitRecord() {
        RiskAssessment a = withDao(Optional.empty()).assess(SID);

        assertFalse(a.assessable());
        assertNull(a.riskScore(), "没有画像时不能给 0 分");
        assertEquals("UNKNOWN", a.riskLevel());
        assertTrue(a.note().contains("未查到该学生的画像记录"), a.note());
        assertEquals(SID, a.studentId());
    }

    @Test
    @DisplayName("有画像但特征全空：仍不给分，note 指出是特征缺失而不是没有记录")
    void portraitExistsButEmpty() {
        RiskAssessment a = withDao(Optional.of(RiskFeatureSet.builder(SID).build())).assess(SID);

        assertFalse(a.assessable());
        assertNull(a.riskScore());
        assertTrue(a.note().contains("画像无任何可用特征"), a.note());
        assertFalse(a.note().contains("未查到该学生的画像记录"),
                "两种缺失的 note 必须能区分开");
    }

    @Test
    @DisplayName("单因子画像：给出分数与一个可回溯因子")
    void singleFactor() {
        RiskAssessment a = withDao(Optional.of(RiskFeatureSet.builder(SID)
                .consumeAvg30d(new BigDecimal("5.00")).build())).assess(SID);

        assertTrue(a.assessable());
        assertEquals(50.00d, a.riskScore(), 0.001d);
        assertEquals("MEDIUM", a.riskLevel());
        assertEquals(1, a.factors().size());
        RiskFactor f = a.factors().get(0);
        assertEquals("consume_avg30d", f.feature());
        assertEquals(new BigDecimal("5.00"), f.value());
    }

    @Test
    @DisplayName("多因子画像：返回前 3 个因子，按贡献降序")
    void multiFactor() {
        RiskAssessment a = withDao(Optional.of(RiskFeatureSet.builder(SID)
                .consumeAvg30d(new BigDecimal("1.00"))
                .failCourseCount(new BigDecimal("3"))
                .gpa(new BigDecimal("0.50"))
                .libGateCount30d(new BigDecimal("0"))
                .loginCount30d(new BigDecimal("0"))
                .build())).assess(SID);

        assertTrue(a.assessable());
        assertEquals(3, a.factors().size());
        assertTrue(a.factors().get(0).contribution()
                        .compareTo(a.factors().get(1).contribution()) >= 0,
                "因子必须按贡献降序");
        assertEquals("HIGH", a.riskLevel());
        assertEquals(1.0d, a.coverage(), 0.0001d);
    }

    @Test
    @DisplayName("规则兜底口径不变：评分器不改变原有阈值规则的存在")
    void ruleFallbackUntouched() {
        // 低消费阈值规则是独立类，风险评分接入后它仍在（本断言防"顺手把规则删了"）
        assertTrue(com.campus.realtime.core.rule.LowConsumeRule.class.getDeclaredMethods().length > 0);
    }
}
