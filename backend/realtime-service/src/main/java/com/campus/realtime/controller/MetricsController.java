package com.campus.realtime.controller;

import com.campus.realtime.common.ApiResponse;
import com.campus.realtime.common.TraceContext;
import com.campus.realtime.service.RealtimeMetricService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/** §5.8 实时指标汇总 {@code GET /api/realtime/metrics}（ADR-09 实时口径 + dataAsOf）。 */
@RestController
@RequestMapping("/api/realtime")
public class MetricsController {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final RealtimeMetricService metricService;

    public MetricsController(RealtimeMetricService metricService) {
        this.metricService = metricService;
    }

    @GetMapping("/metrics")
    public Map<String, Object> metrics() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("todayConsumeTotal", metricService.todayConsumeTotal().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
        data.put("activeStudentCount", metricService.activeStudentCount().intValue());
        data.put("warningCount", metricService.warningCountToday());
        return ApiResponse.body(0, "success", data, FMT.format(LocalDateTime.now()), TraceContext.current());
    }
}
