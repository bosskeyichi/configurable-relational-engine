package com.campus.graph.controller;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.common.R;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dto.GraphSyncMessage;
import com.campus.graph.dto.SyncResultVO;
import com.campus.graph.service.GraphSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部图同步接口（docs/API契约.md §4.7）。
 *
 * <p><b>非前端接口</b>：外部写入统一走 Kafka {@code campus.graph.sync}（确认 Q-D1 + ADR-07），
 * 这个 HTTP 入口只供运维手动补数，需要 {@code X-Internal-Token}，且网关已阻断外部访问。
 */
@RestController
@RequestMapping("/api/graph")
public class GraphSyncController {

    private static final Logger log = LoggerFactory.getLogger(GraphSyncController.class);

    private final GraphSyncService syncService;
    private final GraphProperties props;

    public GraphSyncController(GraphSyncService syncService, GraphProperties props) {
        this.syncService = syncService;
        this.props = props;
    }

    @PostMapping("/sync")
    public R<SyncResultVO> sync(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                @RequestBody GraphSyncMessage msg) {
        if (token == null || !token.equals(props.getSync().getInternalToken())) {
            log.warn("拒绝未授权的图同步请求 nodeType={} nodeId={}", msg == null ? null : msg.getNodeType(),
                    msg == null ? null : msg.getNodeId());
            throw new BizException(ErrorCode.INTERNAL_TOKEN_INVALID);
        }
        if (msg.getSource() == null) {
            msg.setSource("HTTP");
        }
        return R.ok(syncService.apply(msg, msg.getSource()));
    }
}
