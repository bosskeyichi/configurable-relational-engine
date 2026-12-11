package com.campus.realtime.controller;

import com.campus.realtime.common.ApiResponse;
import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.common.TraceContext;
import com.campus.realtime.core.model.LibGateWindow;
import com.campus.realtime.repository.LibGateRepository;
import com.campus.realtime.service.RealtimeMetricService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * §5.5 图书馆入馆实时 {@code GET /api/realtime/lib-gate}。
 *
 * <p>窗口口径：Flink TUMBLE 1h（项目负责人确认 Q-E）；返回按小时升序的点，附带 {@code currentHour}
 * 与 {@code dataAsOf}（ADR-09：实时数据必须标注截止时间）。</p>
 */
@RestController
@RequestMapping("/api/realtime")
public class LibGateController {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:00");

    private final LibGateRepository repository;
    private final RealtimeMetricService metricService;

    public LibGateController(LibGateRepository repository, RealtimeMetricService metricService) {
        this.repository = repository;
        this.metricService = metricService;
    }

    @GetMapping("/lib-gate")
    public Map<String, Object> libGate(@RequestParam(name = "hours", defaultValue = "24") int hours) {
        if (hours < 1 || hours > 72) {
            throw new BizException(ErrorCode.PARAM_INVALID, "hours 取值范围 1–72");
        }
        List<LibGateWindow> rows = new ArrayList<>(repository.recent(hours));
        Collections.reverse(rows);  // 升序，便于前端画折线
        List<Map<String, Object>> points = new ArrayList<>(rows.size());
        int currentHour = 0;
        for (LibGateWindow w : rows) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("hour", HOUR.format(w.getWindowStart()));
            p.put("count", w.getGateCount());
            points.add(p);
            currentHour = w.getGateCount();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("unit", "hour");
        data.put("points", points);
        data.put("currentHour", currentHour);
        return ApiResponse.body(0, "success", data, FMT.format(LocalDateTime.now()), TraceContext.current());
    }
}
