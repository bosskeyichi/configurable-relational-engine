package com.campus.notify.kafka;

import com.campus.notify.domain.WsPushMessage;
import com.campus.notify.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 三个 Kafka 事件的消费者（架构 §3.2 交互矩阵）。
 *
 * <ul>
 *   <li>{@code campus.ws.push}：realtime-service 等发来的推帧请求，直接推 WebSocket；</li>
 *   <li>{@code campus.notice.send}：其他服务按模板发站内信；</li>
 *   <li>{@code campus.warning.event}：预警事件，转成站内信 + 推帧。</li>
 * </ul>
 *
 * <p>三个 topic 都由同一组 group 消费。业务异常只记日志不重试——消息内容本身不合法，
 * 重试只会把同一条坏消息反复处理；基础设施异常则抛出让容器按错误处理器重试。
 */
@Component
public class NotifyConsumer {

    private static final Logger log = LoggerFactory.getLogger(NotifyConsumer.class);

    private final NotificationService notificationService;

    public NotifyConsumer(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @KafkaListener(topics = "${notify.kafka.topic-ws-push:campus.ws.push}",
            groupId = "${notify.kafka.group:notification-service}",
            autoStartup = "${notify.kafka.enabled:false}")
    public void onWsPush(Map<String, Object> message) {
        try {
            notificationService.handleWsPush(toMessage(message));
        } catch (Exception e) {
            log.error("处理 campus.ws.push 失败：{}", e.getMessage(), e);
        }
    }

    @KafkaListener(topics = "${notify.kafka.topic-notice-send:campus.notice.send}",
            groupId = "${notify.kafka.group:notification-service}",
            autoStartup = "${notify.kafka.enabled:false}")
    public void onNoticeSend(Map<String, Object> message) {
        try {
            notificationService.handleNoticeSend(toMessage(message));
        } catch (Exception e) {
            log.error("处理 campus.notice.send 失败：{}", e.getMessage(), e);
        }
    }

    @KafkaListener(topics = "${notify.kafka.topic-warning-event:campus.warning.event}",
            groupId = "${notify.kafka.group:notification-service}",
            autoStartup = "${notify.kafka.enabled:false}")
    public void onWarningEvent(Map<String, Object> event) {
        try {
            notificationService.handleWarningEvent(event);
        } catch (ClassCastException | IllegalArgumentException e) {
            log.warn("预警事件格式不合法，跳过：{}", e.getMessage());
        } catch (Exception e) {
            log.error("处理 campus.warning.event 失败：{}", e.getMessage(), e);
        }
    }

    /**
     * Map 转 DTO。手写转换而不用 ObjectMapper.convertValue：
     * Kafka 反序列化出的 Map 键类型是 Object，Jackson 转换在这种场景下会静默丢字段，
     * 排查成本比手写十行代码高得多。
     */
    private WsPushMessage toMessage(Map<String, Object> m) {
        WsPushMessage msg = new WsPushMessage();
        if (m == null) {
            return msg;
        }
        msg.setMsgType(m.get("msgType") == null ? null : String.valueOf(m.get("msgType")));
        Object receivers = m.get("receiverIds");
        if (receivers instanceof java.util.List<?> list) {
            for (Object o : list) {
                if (o instanceof Number n) {
                    msg.getReceiverIds().add(n.longValue());
                } else if (o != null) {
                    try {
                        msg.getReceiverIds().add(Long.parseLong(String.valueOf(o).trim()));
                    } catch (NumberFormatException ignore) {
                        log.warn("receiverIds 含非法项 {}，已跳过", o);
                    }
                }
            }
        }
        if (m.get("payload") instanceof Map<?, ?> payload) {
            payload.forEach((k, v) -> msg.getPayload().put(String.valueOf(k), v));
        }
        if (m.get("templateCode") != null) {
            msg.setTemplateCode(String.valueOf(m.get("templateCode")));
        }
        if (m.get("vars") instanceof Map<?, ?> vars) {
            vars.forEach((k, v) -> msg.getVars().put(String.valueOf(k), v));
        }
        if (m.get("channels") instanceof java.util.List<?> channels) {
            for (Object o : channels) {
                if (o != null) {
                    msg.getChannels().add(String.valueOf(o).trim().toUpperCase());
                }
            }
        }
        return msg;
    }
}
