package com.campus.graph.controller;

import com.campus.graph.common.R;
import com.campus.graph.dto.AlgoRunResult;
import com.campus.graph.service.AlgoService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 图算法作业手动触发（运维/演示用）。
 *
 * <p>full 档由 spark 作业按 03:00/03:30 定时跑；这里的手动触发用于：
 * 演示"重跑一遍 PageRank"、lite 档预生成结果、以及故障后补跑。
 */
@RestController
@RequestMapping("/api/graph/algo")
public class AlgoController {

    private final AlgoService algoService;

    public AlgoController(AlgoService algoService) {
        this.algoService = algoService;
    }

    @PostMapping("/pagerank")
    public R<AlgoRunResult> pagerank(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate bizDate) {
        return R.ok(algoService.runPageRank(bizDate == null ? LocalDate.now() : bizDate));
    }

    @PostMapping("/lpa")
    public R<AlgoRunResult> lpa(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate bizDate) {
        return R.ok(algoService.runLabelPropagation(bizDate == null ? LocalDate.now() : bizDate));
    }

    @PostMapping("/wcc")
    public R<AlgoRunResult> wcc(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate bizDate) {
        return R.ok(algoService.runConnectedComponents(bizDate == null ? LocalDate.now() : bizDate));
    }
}
