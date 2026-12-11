package com.campus.realtime.controller;

import com.campus.realtime.common.ApiResponse;
import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.core.risk.ExplainableRiskScorer;
import com.campus.realtime.core.risk.RiskAssessment;
import com.campus.realtime.core.risk.RiskFeatureSet;
import com.campus.realtime.service.DataScope;
import com.campus.realtime.service.RiskPredictionService;
import com.campus.realtime.service.WarningService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * §5.10 可解释风险预测端点的出参形状与数据范围。
 *
 * <p>出参形状是契约的一部分：字段名、factors 的每一项、riskScore 为 null 的语义，
 * 前端与报告都按它对接。用 MockHttpServletRequest 直接调控制器，
 * 不起整个上下文——要验的是控制器怎么组响应，不是 Spring 能不能启动。
 */
class RiskControllerTest {

    private static final long SID = 20210001L;

    private RiskPredictionService service;
    private WarningController controller;

    @BeforeEach
    void setUp() {
        service = mock(RiskPredictionService.class);
        controller = new WarningController(mock(WarningService.class), new DataScope(), service);
    }

    private static MockHttpServletRequest scopeAll() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-User-Scope", "ALL");
        request.addHeader("X-User-Id", "10001");
        request.addHeader("X-User-Roles", "ADMIN");
        return request;
    }

    @Test
    @DisplayName("出参含 riskScore 与 factors[{feature,value,contribution}]，字段名与契约一致")
    void responseShape() {
        RiskAssessment assessment = ExplainableRiskScorer.assess(RiskFeatureSet.builder(SID)
                .consumeAvg30d(new BigDecimal("3.00"))
                .gpa(new BigDecimal("1.20"))
                .build());
        when(service.assess(anyLong())).thenReturn(assessment);

        ApiResponse<Map<String, Object>> response = controller.risk(SID, scopeAll());
        Map<String, Object> data = response.getData();

        assertTrue(data.containsKey("riskScore"));
        assertTrue(data.containsKey("riskLevel"));
        assertTrue(data.containsKey("assessable"));
        assertTrue(data.containsKey("coverage"));
        assertTrue(data.containsKey("modelVersion"));
        assertTrue(data.containsKey("factors"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> factors = (List<Map<String, Object>>) data.get("factors");
        assertFalse(factors.isEmpty());
        Map<String, Object> first = factors.get(0);
        assertTrue(first.containsKey("feature"), "因子必须能追到特征名");
        assertTrue(first.containsKey("value"), "因子必须带原始取值");
        assertTrue(first.containsKey("contribution"), "因子必须带贡献值");
        assertTrue(first.containsKey("baseline"));
        assertTrue(first.containsKey("deviation"));
        assertEquals("rule-v1", data.get("modelVersion"));
    }

    @Test
    @DisplayName("无数据时 riskScore 为 null 而不是 0，前端才能区分「数据不足」与「低风险」")
    void notAssessableReturnsNullScore() {
        when(service.assess(anyLong())).thenReturn(
                RiskAssessment.notAssessable(SID, "rule-v1", "未查到该学生的画像记录"));
        Map<String, Object> data = controller.risk(SID, scopeAll()).getData();

        assertNull(data.get("riskScore"));
        assertEquals("UNKNOWN", data.get("riskLevel"));
        assertEquals(Boolean.FALSE, data.get("assessable"));
        assertEquals(List.of(), data.get("factors"));
    }

    @Test
    @DisplayName("SELF 范围只能查本人，查别人 30002")
    void selfScopeCannotReadOthers() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-User-Scope", "SELF");
        request.addHeader("X-User-Id", String.valueOf(SID));

        BizException e = assertThrows(BizException.class, () -> controller.risk(99999999L, request));
        assertEquals(ErrorCode.SCOPE_FORBIDDEN.getCode(), e.getErrorCode().getCode());
    }

    @Test
    @DisplayName("SELF 范围查本人放行")
    void selfScopeCanReadSelf() {
        when(service.assess(anyLong())).thenReturn(
                RiskAssessment.notAssessable(SID, "rule-v1", "x"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-User-Scope", "SELF");
        request.addHeader("X-User-Id", String.valueOf(SID));

        assertEquals(SID, controller.risk(SID, request).getData().get("studentId"));
    }
}
