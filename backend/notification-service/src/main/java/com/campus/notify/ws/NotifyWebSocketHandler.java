package com.campus.notify.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * WebSocket 业务处理器（契约 §7.1）。
 *
 * <p>上行只认两种帧：心跳 PING 与主动请求未读数。其他内容一律忽略而不报错——
 * 客户端版本不一致时多传字段很常见，为未知帧返回错误会让前端无谓地进入重连循环。
 */
@Component
public class NotifyWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(NotifyWebSocketHandler.class);

    public static final String ATTR_USER_ID = "userId";

    private final WsSessionRegistry registry;
    private final ObjectMapper objectMapper;

    public NotifyWebSocketHandler(WsSessionRegistry registry, ObjectMapper objectMapper) {
        this.registry = registry;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        Object userId = session.getAttributes().get(ATTR_USER_ID);
        if (userId == null) {
            // 握手阶段已校验，理论上不会走到这里；防御性关闭，避免匿名连接占用配额
            session.close(CloseStatus.NOT_ACCEPTABLE.withReason("missing userId"));
            return;
        }
        if (!registry.register((Long) userId, session)) {
            session.close(new CloseStatus(1013, "connection limit reached"));
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        registry.touch(session);
        String payload = message.getPayload();
        if (payload == null) {
            return;
        }
        // 心跳最快路径：不解析 JSON，直接回 PONG
        if (payload.contains("\"PING\"")) {
            sendRaw(session, "{\"type\":\"PONG\"}");
            return;
        }
        if (payload.contains("\"unread\"")) {
            sendRaw(session, "{\"type\":\"UNREAD_ACK\"}");
            log.debug("收到未读刷新请求 sessionId={}", session.getId());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Object userId = session.getAttributes().get(ATTR_USER_ID);
        if (userId != null) {
            registry.unregister((Long) userId, session);
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("WS 传输异常 sessionId={}：{}", session.getId(), exception.getMessage());
        Object userId = session.getAttributes().get(ATTR_USER_ID);
        if (userId != null) {
            registry.unregister((Long) userId, session);
        }
    }

    private void sendRaw(WebSocketSession session, String json) {
        if (!session.isOpen()) {
            return;
        }
        synchronized (session) {
            try {
                session.sendMessage(new TextMessage(json));
            } catch (Exception e) {
                log.warn("WS 回帧失败 sessionId={}：{}", session.getId(), e.getMessage());
            }
        }
    }

    /** 组装契约 §7.1 的下行结构，供其他组件复用 */
    public String buildFrame(String msgType, String msgId, Map<String, Object> payload) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("msgType", msgType);
        frame.put("msgId", msgId);
        frame.put("timestamp", System.currentTimeMillis());
        frame.put("payload", payload == null ? Map.of() : payload);
        try {
            return objectMapper.writeValueAsString(frame);
        } catch (Exception e) {
            log.warn("序列化下行帧失败：{}", e.getMessage());
            return "{\"msgType\":\"" + msgType + "\",\"msgId\":\"" + msgId + "\"}";
        }
    }
}
