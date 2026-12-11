package com.campus.analytics.controller;

import com.campus.analytics.common.ApiResponse;
import com.campus.analytics.service.AttributionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 指标异动归因接口（「为什么变了」）。
 *
 * <p>只读：归因是解释已有变化，不产生任何新数据。
 */
@RestController
@RequestMapping("/api/analytics/attribution")
public class AttributionController {

    private final AttributionService service;

    public AttributionController(AttributionService service) {
        this.service = service;
    }

    /**
     * 预警数变化归因。
     *
     * @param days      对比周期长度，默认 7（本周 vs 上周）
     * @param dimension 拆解维度：rule / level / status
     */
    @GetMapping("/warnings")
    public ApiResponse<Map<String, Object>> warnings(
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(defaultValue = "rule") String dimension) {
        return ApiResponse.ok(service.warningAttribution(days, dimension));
    }

    /**
     * 任意指标的变化归因。
     *
     * @param metric    warning（默认）/ consume / visit / hire
     * @param days      对比周期长度
     * @param dimension 拆解维度，各指标支持的值不同：
     *                  consume → merchant / type；visit → dept / emergency；hire → 部门固定
     */
    @GetMapping("/metric")
    public ApiResponse<Map<String, Object>> metric(
            @RequestParam(defaultValue = "warning") String metric,
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(defaultValue = "rule") String dimension) {
        return ApiResponse.ok(service.attributByMetric(metric, days, dimension));
    }
}
