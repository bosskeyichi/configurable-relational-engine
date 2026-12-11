package com.campus.analytics.controller;

import com.campus.analytics.common.ApiResponse;
import com.campus.analytics.dto.ScreenOverviewVO;
import com.campus.analytics.service.ScreenService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 大屏总览（契约 §9.1）。 */
@RestController
@RequestMapping("/api/analytics")
public class ScreenController {

    private final ScreenService screenService;

    public ScreenController(ScreenService screenService) {
        this.screenService = screenService;
    }

    @GetMapping("/screen/overview")
    public ApiResponse<ScreenOverviewVO> overview() {
        return ApiResponse.ok(screenService.overview());
    }
}
