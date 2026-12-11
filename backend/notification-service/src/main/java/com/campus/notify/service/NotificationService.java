package com.campus.notify.service;

import com.campus.notify.common.BizException;
import com.campus.notify.common.ErrorCode;
import com.campus.notify.config.NotifyProperties;
import com.campus.notify.dao.NoticeMessageDao;
import com.campus.notify.domain.NoticeMessage;
import com.campus.notify.domain.NoticeTemplate;
import com.campus.notify.domain.UnreadCount;
import com.campus.notify.domain.WsPushMessage;
import com.campus.notify.ws.NotifyWebSocketHandler;
import com.campus.notify.ws.WsSessionRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 通知发送的核心编排：模板渲染 → 站内信落库 → 未读数递增 → WebSocket 推帧。
 *
 * <p>顺序不能反。必须"先落库再推送"：如果先推帧，用户看到红点但消息表里没有记录，
 * 刷新页面消息就消失了；反过来先落库，即使推送失败，重连后拉未读也能补上，
 * 这正是契约 §7.1 要求"重连后调 §7.3 补偿"能成立的前提。
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final NoticeMessageDao messageDao;
    private final TemplateService templateService;
    private final UnreadService unreadService;
    private final WsSessionRegistry registry;
    private final NotifyWebSocketHandler handler;
    private final NotifyProperties props;
    private final ObjectMapper objectMapper;

    public NotificationService(NoticeMessageDao messageDao, TemplateService templateService,
                               UnreadService unreadService, WsSessionRegistry registry,
                               NotifyWebSocketHandler handler, NotifyProperties props,
                               ObjectMapper objectMapper) {
        this.messageDao = messageDao;
        this.templateService = templateService;
        this.unreadService = unreadService;
        this.registry = registry;
        this.handler = handler;
        this.props = props;
        this.objectMapper = objectMapper;
    }

    /**
     * 按模板发送通知（契约 §7.6）。
     *
     * @return 发送结果：sendId / accepted / channelResult
     */
    public Map<String, Object> sendByTemplate(String templateCode, List<Long> receiverIds,
                                              List<String> channels, Map<String, Object> vars) {
        return sendByTemplate(templateCode, null, receiverIds, channels, vars);
    }

    /**
     * 按模板发送，可显式指定消息类型。
     *
     * <p>msgType 不能硬编码成 NOTICE：模板 {@code WARNING_NOTIFY} 发出去的必须是 WARNING，
     * 否则未读数按类型统计时会全部落到 NOTICE 分项，前端"预警红点"永远不亮。
     * 优先用调用方显式传入的类型，缺省时按模板 code 前缀推断。
     */
    public Map<String, Object> sendByTemplate(String templateCode, String msgType,
                                              List<Long> receiverIds, List<String> channels,
                                              Map<String, Object> vars) {
        NoticeTemplate template = templateService.get(templateCode);
        if (template == null) {
            throw new BizException(ErrorCode.TEMPLATE_NOT_FOUND, templateCode);
        }
        String title = templateService.render(template.getTitle(), vars);
        String content = templateService.render(template.getContent(), vars);

        // 契约里 channels 为空表示"按模板声明的渠道走"，不是"不发"
        List<String> effective = (channels == null || channels.isEmpty())
                ? template.getChannels() : channels;

        String resolvedType = (msgType == null || msgType.isBlank())
                ? inferTypeFromTemplate(templateCode) : msgType;
        return dispatch(templateCode, resolvedType, title, content, null, receiverIds, effective);
    }

    /** 模板 code 前缀 → 消息类型。模板命名约定 WARNING_* / SYSTEM_*，其余按 NOTICE。 */
    private String inferTypeFromTemplate(String templateCode) {
        String code = templateCode == null ? "" : templateCode.toUpperCase();
        if (code.startsWith("WARNING")) {
            return "WARNING";
        }
        if (code.startsWith("SYSTEM")) {
            return "SYSTEM";
        }
        return "NOTICE";
    }

    /**
     * 直接推送一条已成型的内容（供 Kafka campus.ws.push / campus.warning.event 使用）。
     */
    public Map<String, Object> sendDirect(String msgType, String title, String content,
                                          Long bizId, List<Long> receiverIds) {
        return dispatch(null, msgType, title, content, bizId, receiverIds,
                List.of("INBOX", "WS"));
    }

    private Map<String, Object> dispatch(String templateCode, String msgType, String title,
                                         String content, Long bizId, List<Long> receiverIds,
                                         List<String> channels) {
        return dispatch(templateCode, msgType, title, content, bizId, receiverIds, channels, null);
    }

    private Map<String, Object> dispatch(String templateCode, String msgType, String title,
                                         String content, Long bizId, List<Long> receiverIds,
                                         List<String> channels, String level) {
        if (receiverIds == null || receiverIds.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "receiverIds 不能为空");
        }
        String sendId = "n-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String msgTypeResolved = normalizeType(msgType);
        int accepted = 0;
        Map<String, String> channelResult = new LinkedHashMap<>();

        boolean wantInbox = channels.contains("INBOX");
        boolean wantWs = channels.contains("WS");
        boolean wantEmail = channels.contains("EMAIL");

        for (Long receiverId : receiverIds) {
            // 同一条 sendId 对该接收人只生成一条站内信；重投时插不进去，也就不会重复计未读
            String msgId = sendId + "-" + receiverId;
            boolean fresh = false;
            if (wantInbox) {
                NoticeMessage m = new NoticeMessage();
                m.setMsgId(msgId);
                m.setReceiverId(receiverId);
                m.setMsgType(msgTypeResolved);
                m.setTitle(title);
                m.setContent(content);
                m.setBizId(bizId);
                m.setRead(false);
                m.setCreatedAt(LocalDateTime.now());
                fresh = messageDao.insertIfAbsent(m);
                if (fresh) {
                    unreadService.increment(receiverId, msgTypeResolved);
                    accepted++;
                }
            }
            if (wantWs) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("title", title);
                payload.put("content", content);
                // level 必须由调用方传入。早先这里写成从刚 put 的 payload 里反读 level，
                // 结果永远是 NORMAL，预警帧在客户端拿不到严重程度也就无法高亮。
                // 未显式指定时按类型兜底：WARNING 默认 HIGH，否则客户端无法区分预警与普通通知。
                payload.put("level", resolveLevel(level, msgTypeResolved));
                if (bizId != null) {
                    payload.put("bizId", bizId);
                }
                String frame = handler.buildFrame(msgTypeResolved, msgId, payload);
                registry.sendToUser(receiverId, frame);
            }
        }

        channelResult.put("INBOX", wantInbox ? "OK" : "SKIPPED");
        channelResult.put("WS", wantWs ? "OK" : "SKIPPED");
        // 邮件渠道默认 SKIPPED：lite 档无 SMTP，契约 §7.6 明确只记录不阻塞
        channelResult.put("EMAIL", (wantEmail && props.getSend().isEmailEnabled()) ? "OK" : "SKIPPED");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sendId", sendId);
        out.put("accepted", accepted);
        out.put("channelResult", channelResult);
        if (templateCode != null) {
            out.put("templateCode", templateCode);
        }
        log.info("通知已发送 sendId={} type={} 接收人={} 新入库={}",
                sendId, msgTypeResolved, receiverIds.size(), accepted);
        return out;
    }

    /** 消费 Kafka campus.ws.push 的入口：payload 里带 title/content 就直接推帧 */
    public void handleWsPush(WsPushMessage msg) {
        Map<String, Object> payload = msg.getPayload();
        String title = str(payload.get("title"));
        String content = str(payload.get("content"));
        Long bizId = longOf(payload.get("bizId"));
        String type = msg.getMsgType() == null ? "NOTICE" : msg.getMsgType();
        String level = str(payload.get("level"));
        dispatch(null, type, title == null ? "新通知" : title,
                content == null ? "" : content, bizId, msg.getReceiverIds(),
                List.of("INBOX", "WS"), level);
    }

    /** 消费 campus.notice.send：走模板 */
    public void handleNoticeSend(WsPushMessage msg) {
        sendByTemplate(msg.getTemplateCode(), msg.getMsgType(), msg.getReceiverIds(),
                msg.getChannels(), msg.getVars());
    }

    /** 消费 campus.warning.event：预警事件转成站内信 + 推帧 */
    public void handleWarningEvent(Map<String, Object> event) {
        Long studentId = longOf(event.get("studentId"));
        String ruleCode = str(event.get("ruleCode"));
        String level = str(event.get("level"));
        String detail = str(event.get("detail"));
        if (studentId == null) {
            log.warn("预警事件缺少 studentId，跳过：{}", event);
            return;
        }
        String title = "困难学生预警";
        String content = detail == null || detail.isBlank()
                ? "触发规则 " + ruleCode + "，请及时关注。" : detail;
        dispatch("WARNING_NOTIFY", "WARNING", title, content,
                longOf(event.get("warningId")), List.of(studentId), List.of("INBOX", "WS"),
                level == null ? "HIGH" : level);
    }

    /**
     * 消息列表（契约 §7.2）。同时返回总数，前端分页器要用。
     */
    public Map<String, Object> listMessages(long userId, int page, int size, Boolean read, String msgType) {
        int safeSize = Math.max(1, Math.min(100, size));
        int safePage = Math.max(1, page);
        int offset = (safePage - 1) * safeSize;
        List<NoticeMessage> records = messageDao.page(userId, read, msgType, offset, safeSize);
        long total = messageDao.count(userId, read, msgType);

        List<Map<String, Object>> list = new ArrayList<>(records.size());
        for (NoticeMessage m : records) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("msgId", m.getMsgId());
            item.put("msgType", m.getMsgType());
            item.put("title", m.getTitle());
            item.put("content", m.getContent());
            item.put("read", m.isRead());
            item.put("createdAt", m.getCreatedAt());
            item.put("bizId", m.getBizId());
            list.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", list);
        out.put("total", total);
        out.put("page", safePage);
        out.put("size", safeSize);
        return out;
    }

    /** 未读数（契约 §7.3）：出参结构 {total, byType{...}} */
    public Map<String, Object> unreadCount(long userId) {
        UnreadCount count = unreadService.get(userId);
        Map<String, Object> byType = new LinkedHashMap<>();
        byType.put("WARNING", count.getWarning());
        byType.put("NOTICE", count.getNotice());
        byType.put("SYSTEM", count.getSystem());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", count.getTotal());
        out.put("byType", byType);
        return out;
    }

    /**
     * 标记单条已读（契约 §7.4）。
     *
     * <p>按 (msgId, 当前用户) 定位而不是只按 msgId：只按 msgId 改会让任何登录用户
     * 都能把别人的消息标成已读。
     */
    public Map<String, Object> markRead(long userId, String msgId) {
        NoticeMessage m = messageDao.findOne(msgId, userId);
        if (m == null) {
            throw new BizException(ErrorCode.NOT_FOUND, msgId);
        }
        int changed = messageDao.markRead(msgId, userId);
        if (changed > 0) {
            unreadService.decrement(userId, m.getMsgType(), 1);
        }
        UnreadCount count = unreadService.get(userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("unreadTotal", count.getTotal());
        return out;
    }

    /** 全部已读（契约 §7.5）。批量操作后整体重算而未逐条递减，避免并发下计数漂移 */
    public Map<String, Object> markAllRead(long userId, String msgType) {
        List<String> types = messageDao.unreadTypes(userId, msgType);
        int changed = messageDao.markAllRead(userId, msgType);
        UnreadCount count = unreadService.refresh(userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("changed", changed);
        out.put("types", types);
        out.put("unreadTotal", count.getTotal());
        return out;
    }

    /** 未显式给定 level 时按消息类型兜底，避免预警帧被当成普通通知渲染 */
    private String resolveLevel(String level, String msgType) {
        if (level != null && !level.isBlank()) {
            return level;
        }
        return "WARNING".equals(msgType) ? "HIGH" : "NORMAL";
    }

    private String normalizeType(String msgType) {
        if (msgType == null || msgType.isBlank()) {
            return "NOTICE";
        }
        String up = msgType.trim().toUpperCase();
        return ("WARNING".equals(up) || "NOTICE".equals(up) || "SYSTEM".equals(up)) ? up : "NOTICE";
    }

    private String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private Long longOf(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
