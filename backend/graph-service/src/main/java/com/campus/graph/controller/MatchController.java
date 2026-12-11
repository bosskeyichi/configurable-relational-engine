package com.campus.graph.controller;

import com.campus.graph.common.R;
import com.campus.graph.dto.MatchResponseVO;
import com.campus.graph.service.BilateralMatchService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供需双边匹配接口（docs/API契约.md §4.10）。
 *
 * <p>主路径 {@code /api/graph/recommend/match}，别名 {@code /api/graph/match/bilateral} 指向同一实现，
 * 供早期接入方使用；新增调用一律用主路径。两个路径共用一个方法，不写两套——
 * 两套实现迟早会出现"别名返回旧口径"的分叉。
 */
@RestController
public class MatchController {

    private final BilateralMatchService matchService;

    public MatchController(BilateralMatchService matchService) {
        this.matchService = matchService;
    }

    /**
     * §4.10 主路径。
     *
     * <p>{@code onlyOpen} 缺省 true：只推还开放接单（status=published）的任务。
     * 传 false 时不按状态过滤，留给对账排查——默认值必须是业务上正确的那个，
     * 否则每个调用方都得记住补一个参数才不出错。
     */
    @GetMapping("/api/graph/recommend/match")
    public R<MatchResponseVO> match(@RequestParam("taskId") String taskId,
                                    @RequestParam(value = "top", required = false) Integer top,
                                    @RequestParam(value = "onlyOpen", required = false, defaultValue = "true")
                                    boolean onlyOpen) {
        return R.ok(matchService.match(taskId, top, onlyOpen));
    }

    /** §4.10 别名：早期接入方在用，行为与主路径逐字一致 */
    @GetMapping("/api/graph/match/bilateral")
    public R<MatchResponseVO> bilateral(@RequestParam("taskId") String taskId,
                                        @RequestParam(value = "top", required = false) Integer top,
                                        @RequestParam(value = "onlyOpen", required = false, defaultValue = "true")
                                        boolean onlyOpen) {
        return R.ok(matchService.match(taskId, top, onlyOpen));
    }
}
