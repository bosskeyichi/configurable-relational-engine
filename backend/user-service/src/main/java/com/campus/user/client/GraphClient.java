package com.campus.user.client;

import com.campus.common.api.R;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * graph-service 只读客户端（ADR-07：user-service 只读图，绝不写 Neo4j）。
 *
 * <p>graph-service 由 T4c 交付；未上线时降级为空列表并记录告警，避免阻断主流程。
 */
@Component
public class GraphClient {

    private static final Logger log = LoggerFactory.getLogger(GraphClient.class);

    private final GraphServiceApi api;

    public GraphClient(GraphServiceApi api) {
        this.api = api;
    }

    /** 契约 §2.5：可能认识的人（读 graph-service /api/graph/recommend/classmates）。 */
    public List<Map<String, Object>> classmates(long studentId, int limit) {
        try {
            R<List<Map<String, Object>>> resp = api.classmates(studentId, limit);
            if (resp != null && resp.isSuccess() && resp.getData() != null) {
                return resp.getData();
            }
            log.warn("graph-service 返回异常，降级为空同学列表 studentId={}", studentId);
        } catch (RuntimeException e) {
            log.warn("graph-service 不可用，降级为空同学列表 studentId={} err={}", studentId, e.getMessage());
        }
        return List.of();
    }
}
