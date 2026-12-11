package com.campus.ai.controller;

import com.campus.ai.common.ApiResponse;
import com.campus.ai.evidence.GraphNodeCatalogClient;
import com.campus.ai.evidence.RecallEvalSetBuilder;
import com.campus.ai.evidence.VectorBackfillRunner;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 语义向量回填与召回评估集（§104 E2-4，MEMORY §115 遗留项）。
 *
 * <h3>为什么这些入口放在 ai-service 而不是脚本</h3>
 * 回填要用嵌入客户端、pgvector 存取与图节点目录三样，都是本服务已经装配好的 bean。
 * 另写一个独立脚本就得把这三样重新拼一遍，配置来源也会分叉——
 * 脚本连 A 库、服务连 B 库这种事故在只跑过一次的环境里发现不了。
 *
 * <h3>为什么默认是只读的 {@code /inspect}</h3>
 * 写全表向量是不可逆的批量动作（覆盖同 key 的旧向量）。先让调用方看清"现在表里是什么样、
 * 图里有多少节点"，再决定要不要写。写入口 {@code /run} 需要显式 POST。
 */
@RestController
@RequestMapping("/api/ai/vector")
public class VectorBackfillController {

    private final VectorBackfillRunner runner;
    private final GraphNodeCatalogClient catalog;
    private final RecallEvalSetBuilder evalSetBuilder;

    public VectorBackfillController(VectorBackfillRunner runner, GraphNodeCatalogClient catalog) {
        this.runner = runner;
        this.catalog = catalog;
        this.evalSetBuilder = new RecallEvalSetBuilder();
    }

    /** 只读核对：表里的列类型、条数、维数分布、按类型与租户分布、图规模。 */
    @GetMapping("/inspect")
    public Map<String, Object> inspect() {
        return ApiResponse.ok(runner.inspect());
    }

    /**
     * 执行回填。
     *
     * <p>{@code dryRun=true} 只取目录并报告将要回填多少条，不写库——生产上先看后写。
     */
    @PostMapping("/run")
    public Map<String, Object> run(@RequestParam(required = false) String nodeType,
                                   @RequestParam(required = false, defaultValue = "0") int batchSize,
                                   @RequestParam(required = false, defaultValue = "0") int limit,
                                   @RequestParam(required = false, defaultValue = "false") boolean dryRun) {
        if (dryRun) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("dryRun", true);
            out.put("inspect", runner.inspect());
            try {
                List<GraphNodeCatalogClient.CatalogNode> nodes = catalog.allNodes();
                out.put("catalogNodes", nodes.size());
                out.put("wouldBackfill", nodes.stream()
                        .filter(n -> nodeType == null || nodeType.isBlank()
                                || nodeType.equalsIgnoreCase(n.nodeType()))
                        .count());
            } catch (RuntimeException e) {
                // 取不到目录时如实标降级，不把 0 当结果。
                out.put("degraded", true);
                out.put("degradedReason", e.getMessage());
            }
            return ApiResponse.ok(out);
        }
        return ApiResponse.ok(runner.run(nodeType, batchSize, limit).toView());
    }

    /**
     * 构造召回评估集（链路侧支撑）。判分不在这里做，见 {@link RecallEvalSetBuilder} 的说明。
     */
    @GetMapping("/eval-set")
    public Map<String, Object> evalSet(@RequestParam(required = false, defaultValue = "50") int maxCases,
                                       @RequestParam(required = false, defaultValue = "3") int relevantK) {
        List<GraphNodeCatalogClient.CatalogNode> nodes = catalog.allNodes();
        return ApiResponse.ok(evalSetBuilder.build(nodes, maxCases, relevantK).toView());
    }
}
