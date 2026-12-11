package com.campus.realtime.service;

import com.campus.realtime.config.RealtimeProperties;
import com.campus.realtime.domain.WarningEventRow;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 事件发布器 —— <b>ADR-18 的落点</b>：realtime-service 不持有 WebSocket 连接，
 * 只向 Kafka 发 {@code campus.warning.event} 与 {@code campus.ws.push}，
 * 由 notification-service 消费后推帧（架构 §3.2 交互矩阵）。
 *
 * <p>Kafka 不可用时（lite 档 {@code campus.realtime.kafka-enabled=false}）只记录日志，
 * 不抛异常 —— 保证预警落库这一核心结果不受中间件缺失影响。</p>
 */
@Service
public class WarningEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(WarningEventPublisher.class);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final RealtimeProperties props;
    private final ObjectMapper mapper;

    public WarningEventPublisher(KafkaTemplate<String, String> kafkaTemplate, RealtimeProperties props, ObjectMapper mapper) {
        this.kafkaTemplate = kafkaTemplate;
        this.props = props;
        this.mapper = mapper;
    }

    /** 发 campus.warning.event（分区键 studentId，至少一次 + 业务幂等）。 */
    public void publishWarning(WarningEventRow row) {
        try {
            ObjectNode node = mapper.createObjectNode();
            node.put("warningId", row.getId());
            node.put("studentId", row.getStudentId());
            node.put("studentName", row.getStudentName());
            node.put("ruleCode", row.getRuleCode());
            node.put("level", row.getLevel());
            node.put("occurredAt", row.getOccurredAt() == null ? null : row.getOccurredAt().toString());
            node.put("bizDate", row.getBizDate() == null ? null : row.getBizDate().toString());
            node.put("detailJson", row.getDetailJson());
            send(props.getWarningTopic(), String.valueOf(row.getStudentId()), mapper.writeValueAsString(node));

            publishWsPush(List.of(receiverOf(row)), "WARNING",
                    row.getStudentName() + " 触发「" + row.getRuleCode() + "」预警",
                    "学生 " + row.getStudentName() + " 连续 3 天消费低于 10 元", row.getLevel(), row.getId());
        } catch (Exception e) {
            log.warn("预警事件发布失败（不影响落库）warningId={} err={}", row.getId(), e.getMessage());
        }
    }

    /** 发 campus.ws.push：{msgType, receiverIds[], payload}（架构 §3.2 topic 表口径）。 */
    public void publishWsPush(List<Long> receiverIds, String msgType, String title, String content, String level, Long bizId) {
        try {
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("msgType", msgType);
            msg.put("receiverIds", receiverIds);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("title", title);
            payload.put("content", content);
            payload.put("level", level);
            payload.put("bizId", bizId);
            payload.put("timestamp", System.currentTimeMillis());
            msg.put("payload", payload);
            send(props.getWsPushTopic(), String.valueOf(receiverIds.isEmpty() ? 0 : receiverIds.get(0)),
                    mapper.writeValueAsString(msg));
        } catch (Exception e) {
            log.warn("WS 推送事件发布失败（ADR-18 由 notification-service 兜底重试）err={}", e.getMessage());
        }
    }

    /** 演示用：辅导员（班级）作为接收人；真实部署由 notification-service 按 class 解析辅导员。 */
    private long receiverOf(WarningEventRow row) {
        return row.getClassId() == null ? 0L : row.getClassId();
    }

    private void send(String topic, String key, String value) {
        if (!props.isKafkaEnabled()) {
            log.info("[Kafka 未启用] 模拟发送 topic={} key={} value={}", topic, key, value);
            return;
        }
        kafkaTemplate.send(topic, key, value).whenComplete((r, ex) -> {
            if (ex != null) {
                log.warn("Kafka 发送失败 topic={} key={} err={}", topic, key, ex.getMessage());
            }
        });
    }
}
