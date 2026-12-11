package com.campus.graph.kafka;

import com.campus.graph.dto.GraphSyncMessage;
import com.campus.graph.service.GraphSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 消费 {@code campus.graph.sync}，异步把其他服务提交的图变更写进 Neo4j。
 *
 * <p>这是 ADR-07 规定的<b>唯一外部写入通道</b>：user-service 改学生资料、data-service 导入选课，
 * 都只能发这个消息，不能直连 Neo4j。
 *
 * <p>可靠性：
 * <ul>
 *   <li>幂等靠 {@link GraphSyncMessage#getEventId()}，Kafka at-least-once 重复投递不会重复写；</li>
 *   <li>业务校验失败（40001）不重试——消息本身非法，重试无意义；</li>
 *   <li>基础设施异常抛出让容器按 errorHandler 重试，并写 graph_sync_log 留痕。</li>
 * </ul>
 */
@Component
public class GraphSyncConsumer {

    private static final Logger log = LoggerFactory.getLogger(GraphSyncConsumer.class);

    private final GraphSyncService syncService;

    public GraphSyncConsumer(GraphSyncService syncService) {
        this.syncService = syncService;
    }

    @KafkaListener(
            topics = "${graph.sync.topic:campus.graph.sync}",
            groupId = "${graph.sync.group:graph-service-sync}",
            autoStartup = "${graph.sync.enabled:false}"
    )
    public void onMessage(GraphSyncMessage message) {
        try {
            var result = syncService.apply(message, "KAFKA");
            log.debug("图同步成功 nodeType={} nodeId={} written={} edges={}",
                    message.getNodeType(), message.getNodeId(), result.getWritten(), result.getEdgesWritten());
        } catch (com.campus.graph.common.BizException e) {
            log.warn("图同步被拒绝（不重试）nodeType={} nodeId={}：{}",
                    message.getNodeType(), message.getNodeId(), e.getMessage());
        }
    }
}
