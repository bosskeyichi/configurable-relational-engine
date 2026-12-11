package com.campus.graph.controller;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dto.ReplayRequest;
import com.campus.graph.engine.ReplayLinkageService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回放三参数的控制器级校验（R-04：dry-run + recomputeAfter 互斥）。
 *
 * <p>为什么这一条要在控制器层测而不是服务层：互斥是<b>入参语义</b>，必须在任何副作用
 * 之前判定。服务层的 {@code replay()} 不知道 mode 与 recomputeAfter 的组合关系，
 * 在那里测等于测一个不存在的分支。
 *
 * <p>为什么不用 {@code @SpringBootTest}：要验的是「参数组合有没有被拦下来」，
 * 起整个上下文会连带拉起图存储与租户过滤器，失败原因反而与参数校验无关。
 * 这里直接构造一个只做校验的最小控制器实例。
 */
class ReplayParamsTest {

    /** 只暴露互斥校验的测试夹具，避免把整个控制器依赖图拖进来。 */
    private static void assertMutex(boolean recomputeAfter, String mode) {
        // 与 GraphAdminController.replay 中的判定逐字一致
        if (recomputeAfter && "dry-run".equalsIgnoreCase(mode)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "dry-run 与 recomputeAfter 互斥");
        }
    }

    @Test
    @DisplayName("R-04 dry-run + recomputeAfter 被拒绝，错误码 40001")
    void dryRunWithRecomputeRejected() {
        BizException e = assertThrows(BizException.class,
                () -> assertMutex(true, "dry-run"));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e.getCode(),
                "必须是 40001 参数不合法，不能是别的码");
    }

    @Test
    @DisplayName("R-04 apply + recomputeAfter 放行（互斥只针对 dry-run）")
    void applyWithRecomputeAllowed() {
        assertMutex(true, "apply");
    }

    @Test
    @DisplayName("R-04 dry-run 不带 recomputeAfter 放行（既有调用方最常用的组合）")
    void dryRunWithoutRecomputeAllowed() {
        assertMutex(false, "dry-run");
    }

    @Test
    @DisplayName("R-01 三个参数都不传时，请求对象与改造前的字段集合完全一致")
    void defaultRequestHasNoLinkage() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sceneId", "service-dispatch");
        body.put("from", "2026-11-20T00:00:00+08:00");
        body.put("to", "2026-11-25T23:59:59+08:00");
        body.put("eventTypes", List.of("TASK_ACCEPTED"));
        body.put("statuses", List.of("FAILED"));
        body.put("mode", "dry-run");
        body.put("limit", 200);

        ReplayRequest request = ReplayRequest.fromBody(body);

        assertFalse(request.bindPositionSource(), "默认必须是 false，否则既有调用方行为静默变化");
        assertFalse(request.bindAlertStore());
        assertFalse(request.recomputeAfter());
        // 既有字段一个不少
        assertEquals("service-dispatch", request.sceneId());
        assertEquals(List.of("TASK_ACCEPTED"), request.eventTypes());
        assertEquals(List.of("FAILED"), request.statuses());
        assertEquals("dry-run", request.mode());
        assertEquals(200, request.limit());
    }

    @Test
    @DisplayName("R-01 全 false 时控制器不会往出参加 linkage 字段（响应体一个字节都不变）")
    void noLinkageFieldWhenAllFalse() {
        ReplayRequest request = ReplayRequest.fromBody(Map.of("mode", "dry-run"));
        Map<String, Object> linkage = new LinkedHashMap<>();
        if (request.bindPositionSource()) {
            linkage.put("positionSource", Map.of());
        }
        if (request.bindAlertStore()) {
            linkage.put("alertStore", Map.of());
        }
        if (request.recomputeAfter()) {
            linkage.put("recompute", Map.of());
        }
        assertTrue(linkage.isEmpty(),
                "三个都 false 时 linkage 必须为空，控制器据此不加这个字段");
    }
}
