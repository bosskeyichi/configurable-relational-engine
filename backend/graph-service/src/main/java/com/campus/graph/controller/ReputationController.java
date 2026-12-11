package com.campus.graph.controller;

import com.campus.graph.common.R;
import com.campus.graph.dto.ReputationBoardVO;
import com.campus.graph.dto.ReputationVO;
import com.campus.graph.service.ReputationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 接单者信誉接口（docs/第四轮设计与候选落实.md §1.5）。
 *
 * <p>两个路径共用同一个服务方法：榜单与单查如果各算各的，迟早会出现
 * "榜单里第 3 名查出来是另一个分"的分叉。
 */
@RestController
public class ReputationController {

    private final ReputationService reputationService;

    public ReputationController(ReputationService reputationService) {
        this.reputationService = reputationService;
    }

    /** 信誉榜：按传播分排序，同分按 workerId 升序。 */
    @GetMapping("/api/graph/reputation/rank")
    public R<ReputationBoardVO> rank(@RequestParam(value = "top", required = false) Integer top) {
        return R.ok(reputationService.rank(top));
    }

    /** 单个接单者：workerId 支持 WK:3001 与裸 id 两种写法。 */
    @GetMapping("/api/graph/reputation/worker/{workerId}")
    public R<ReputationVO> worker(@PathVariable("workerId") String workerId) {
        return R.ok(reputationService.one(workerId));
    }
}
