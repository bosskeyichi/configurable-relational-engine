package com.campus.graph.dto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回放入参解析（R-01：三个参数默认 false）。
 *
 * <p>为什么解析要单独测：控制器原来逐个 {@code asText(body,"x")} 取值，拼错 key 或类型
 * 不对都静默得到 null、退化成默认值。三个布尔参数一旦静默退化，调用方以为开了联动、
 * 实际没开，而回放结果看起来完全正常——这种「开了但没生效」最难查。
 */
class ReplayRequestTest {

    @Test
    @DisplayName("R-01 请求体不含三个联动参数时全部为 false（既有调用方行为不变）")
    void defaultsAreFalse() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sceneId", "service-dispatch");
        body.put("mode", "apply");

        ReplayRequest request = ReplayRequest.fromBody(body);

        assertFalse(request.bindPositionSource());
        assertFalse(request.bindAlertStore());
        assertFalse(request.recomputeAfter());
        assertEquals("service-dispatch", request.sceneId());
        assertEquals("apply", request.mode());
    }

    @Test
    @DisplayName("R-01 空请求体与 null 请求体都解析成全 false，不抛异常")
    void nullAndEmptyBodyAreSafe() {
        ReplayRequest empty = ReplayRequest.fromBody(Map.of());
        assertFalse(empty.bindPositionSource());
        assertFalse(empty.bindAlertStore());
        assertFalse(empty.recomputeAfter());

        ReplayRequest nullBody = ReplayRequest.fromBody(null);
        assertFalse(nullBody.bindPositionSource());
        assertFalse(nullBody.bindAlertStore());
        assertFalse(nullBody.recomputeAfter());
        assertNull(nullBody.sceneId());
    }

    @Test
    @DisplayName("显式 true 被读到，三个参数互相独立")
    void explicitTrueIsRead() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("bindPositionSource", true);

        ReplayRequest onlyPosition = ReplayRequest.fromBody(body);
        assertTrue(onlyPosition.bindPositionSource());
        assertFalse(onlyPosition.bindAlertStore(), "三个参数必须互相独立");
        assertFalse(onlyPosition.recomputeAfter());

        body.put("bindAlertStore", true);
        body.put("recomputeAfter", true);
        ReplayRequest all = ReplayRequest.fromBody(body);
        assertTrue(all.bindPositionSource());
        assertTrue(all.bindAlertStore());
        assertTrue(all.recomputeAfter());
    }

    @Test
    @DisplayName("字符串 \"true\" 也认（表单与 JSON 两种提交方式都可能出现）")
    void stringTrueIsAccepted() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("bindAlertStore", "true");

        assertTrue(ReplayRequest.fromBody(body).bindAlertStore());
    }

    @Test
    @DisplayName("模糊值不当 true：yes/1/on 一律 false，避免「随手写个值以为开了」")
    void fuzzyValuesAreNotTrue() {
        for (String value : List.of("yes", "1", "on", "TRUE ", "")) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("recomputeAfter", value);
            // "TRUE " 会被 trim 后匹配（大小写与空白不敏感），其余不是 true 语义
            boolean expected = "TRUE ".equals(value);
            assertEquals(expected, ReplayRequest.fromBody(body).recomputeAfter(),
                    "值 [" + value + "] 的解析结果不符合预期");
        }
    }

    @Test
    @DisplayName("既有字段解析不变：eventTypes 数组与逗号串都认")
    void existingFieldsUnchanged() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventTypes", List.of("TASK_ACCEPTED"));
        body.put("statuses", "FAILED,PENDING");
        body.put("limit", 100);

        ReplayRequest request = ReplayRequest.fromBody(body);

        assertEquals(List.of("TASK_ACCEPTED"), request.eventTypes());
        assertEquals(List.of("FAILED", "PENDING"), request.statuses());
        assertEquals(100, request.limit());
    }
}
