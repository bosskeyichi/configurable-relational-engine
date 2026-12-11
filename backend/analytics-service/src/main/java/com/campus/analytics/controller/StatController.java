package com.campus.analytics.controller;

import com.campus.analytics.common.ApiResponse;
import com.campus.analytics.dto.StatSeriesVO;
import com.campus.analytics.service.StatService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 专项统计（契约 §9.2）。 */
@RestController
@RequestMapping("/api/analytics")
public class StatController {

    private final StatService statService;

    public StatController(StatService statService) {
        this.statService = statService;
    }

    @GetMapping("/stats/{metric}")
    public ApiResponse<StatSeriesVO> stats(@PathVariable String metric,
                                            @RequestParam(required = false) String from,
                                            @RequestParam(required = false) String to,
                                            @RequestParam(required = false) String granularity) {
        return ApiResponse.ok(statService.stat(metric, from, to, granularity));
    }
}
