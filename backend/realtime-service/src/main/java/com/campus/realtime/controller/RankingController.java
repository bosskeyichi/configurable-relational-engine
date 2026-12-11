package com.campus.realtime.controller;

import com.campus.realtime.common.ApiResponse;
import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.common.TraceContext;
import com.campus.realtime.service.RankingService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * §5.6 实时排行榜 {@code GET /api/realtime/rank/{type}}（Redis ZSET，ADR-09 实时口径）。
 *
 * <p>响应与 API 契约一致：{@code { "code":0, "data":[...], "dataAsOf":"…" }}，
 * 另附 {@code degraded} 标记（Redis 不可用时为 true，表示当前为进程内降级排名，架构 §10.4）。</p>
 */
@RestController
@RequestMapping("/api/realtime")
public class RankingController {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final RankingService rankingService;

    public RankingController(RankingService rankingService) {
        this.rankingService = rankingService;
    }

    @GetMapping("/rank/{type}")
    public Map<String, Object> rank(@PathVariable("type") String type,
                                    @RequestParam(name = "top", defaultValue = "10") int top) {
        if (!"course".equalsIgnoreCase(type) && !"club".equalsIgnoreCase(type)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "type 仅支持 course|club");
        }
        if (top < 1 || top > 50) {
            throw new BizException(ErrorCode.PARAM_INVALID, "top 取值范围 1–50");
        }
        List<Map<String, Object>> data = rankingService.top(type, top);
        Map<String, Object> body = ApiResponse.body(0, "success", data,
                FMT.format(rankingService.dataAsOf()), TraceContext.current());
        body.put("degraded", rankingService.isDegraded());
        return body;
    }
}
