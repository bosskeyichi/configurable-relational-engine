package com.campus.notify.service;

import com.campus.notify.common.BizException;
import com.campus.notify.common.ErrorCode;
import com.campus.notify.dao.DirectMessageDao;
import com.campus.notify.ws.WsSessionRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 点对点消息服务。
 *
 * <p>发送即落库再推送：先写库、后推 WS。反过来（先推后写）在消费者下线时消息就丢了，
 * 而「发出去的东西对方一定能看到」是这个功能的基本承诺。
 *
 * <p>推送失败不影响发送结果：对方不在线时要能读到历史消息，落库已经保证了这一点。
 */
@Service
public class DirectMessageService {

    private static final Logger log = LoggerFactory.getLogger(DirectMessageService.class);

    private final DirectMessageDao dao;
    private final WsSessionRegistry registry;
    private final ObjectMapper mapper;

    public DirectMessageService(DirectMessageDao dao, WsSessionRegistry registry, ObjectMapper mapper) {
        this.dao = dao;
        this.registry = registry;
        this.mapper = mapper;
    }

    /**
     * 发一条消息。
     *
     * @param sceneId  当前场景（三场景通讯录彼此隔离）
     * @param senderId 发送者账号 ID
     * @param receiverId 接收者账号 ID
     */
    public Map<String, Object> send(String sceneId, long senderId, String senderName,
                                    long receiverId, String receiverName, String content) {
        if (content == null || content.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "消息内容不能为空");
        }
        if (content.length() > 2000) {
            throw new BizException(ErrorCode.PARAM_INVALID, "消息内容不能超过 2000 字");
        }
        if (senderId == receiverId) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不能给自己发消息");
        }
        long id = dao.insert(sceneId, senderId, senderName, receiverId, receiverName, content.trim());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("delivered", pushToReceiver(sceneId, senderId, senderName, receiverId, content.trim()));
        return out;
    }

    /** 推 WS 帧；返回是否推到了在线连接。 */
    private boolean pushToReceiver(String sceneId, long senderId, String senderName,
                                   long receiverId, String content) {
        try {
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("type", "DM");
            frame.put("sceneId", sceneId);
            frame.put("senderId", senderId);
            frame.put("senderName", senderName);
            frame.put("content", content);
            frame.put("sentAt", java.time.LocalDateTime.now().toString());
            int sent = registry.sendToUser(receiverId, mapper.writeValueAsString(frame));
            return sent > 0;
        } catch (Exception e) {
            // 推送只是「更快的到达方式」，落库已经保证了消息不丢
            log.warn("消息已落库但 WS 推送失败 receiver={}：{}", receiverId, e.getMessage());
            return false;
        }
    }

    public List<Map<String, Object>> conversation(String sceneId, long selfId, long peerId,
                                                   int page, int size) {
        int p = Math.max(1, page);
        int s = Math.max(1, Math.min(100, size));
        return dao.conversation(sceneId, selfId, peerId, (p - 1) * s, s);
    }

    /** 会话列表；给每个对端补上显示名。 */
    public List<Map<String, Object>> conversations(String sceneId, long selfId) {
        List<Map<String, Object>> rows = dao.conversations(sceneId, selfId);
        for (Map<String, Object> row : rows) {
            long peerId = ((Number) row.get("peerId")).longValue();
            String name = dao.peerName(sceneId, peerId);
            row.put("peerName", name == null || name.isBlank() ? ("用户" + peerId) : name);
        }
        return rows;
    }

    public int markRead(String sceneId, long selfId, long peerId) {
        return dao.markRead(sceneId, selfId, peerId);
    }

    public int unreadTotal(String sceneId, long selfId) {
        return dao.unreadTotal(sceneId, selfId);
    }
}
