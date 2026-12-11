package com.campus.notify.controller;

import com.campus.notify.common.BizException;
import com.campus.notify.common.ErrorCode;
import com.campus.notify.common.R;
import com.campus.notify.config.NotifyProperties;
import com.campus.notify.service.NotificationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 站内信与通知接口（docs/API契约.md §7.2-§7.6）。
 *
 * <p>用户身份取自网关透传的 X-User-Id。这里不做 JWT 解析：网关已完成校验，
 * 服务内重复解析既浪费又容易和网关的密钥版本不一致。
 */
@RestController
@RequestMapping("/api/notify")
public class NotifyController {

    private static final Logger log = LoggerFactory.getLogger(NotifyController.class);

    private final NotificationService notificationService;
    private final NotifyProperties props;
    private final ObjectMapper objectMapper;

    public NotifyController(NotificationService notificationService, NotifyProperties props,
                            ObjectMapper objectMapper) {
        this.notificationService = notificationService;
        this.props = props;
        this.objectMapper = objectMapper;
    }

    /** §7.2 消息列表 */
    @GetMapping("/messages")
    public R<Map<String, Object>> messages(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) Boolean read,
            @RequestParam(required = false) String msgType,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        return R.ok(notificationService.listMessages(currentUser(userId), page, size, read, msgType));
    }

    /** §7.3 未读数 */
    @GetMapping("/unread-count")
    public R<Map<String, Object>> unreadCount(
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        return R.ok(notificationService.unreadCount(currentUser(userId)));
    }

    /** §7.4 标记单条已读 */
    @PutMapping("/messages/{msgId}/read")
    public R<Map<String, Object>> markRead(
            @PathVariable String msgId,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        return R.ok(notificationService.markRead(currentUser(userId), msgId));
    }

    /** §7.5 全部已读 */
    @PutMapping("/messages/read-all")
    public R<Map<String, Object>> markAllRead(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        Object msgType = body == null ? null : body.get("msgType");
        return R.ok(notificationService.markAllRead(currentUser(userId),
                msgType == null ? null : String.valueOf(msgType)));
    }

    /**
     * §7.6 发送通知。
     *
     * <p>鉴权：ADMIN 角色 或 内部服务令牌（X-Internal-Token）。
     * 之所以保留两条通路，是因为预警由 realtime-service 内部调用，
     * 它没有用户身份只有服务身份。
     */
    @PostMapping("/send")
    public R<Map<String, Object>> send(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestHeader(value = "X-User-Role", required = false) String role) {
        boolean internalOk = token != null && token.equals(props.getSend().getInternalToken())
                && props.getSend().getInternalToken() != null
                && !props.getSend().getInternalToken().isBlank();
        boolean adminOk = role != null && "ADMIN".equalsIgnoreCase(role);
        if (!internalOk && !adminOk) {
            log.warn("拒绝发送通知：既无有效内部令牌也无 ADMIN 角色");
            throw new BizException(ErrorCode.NO_PERMISSION, "发送通知需要 ADMIN 或内部令牌");
        }

        String templateCode = str(body.get("templateCode"));
        List<Long> receiverIds = toLongList(body.get("receiverIds"));
        List<String> channels = toStringList(body.get("channels"));
        @SuppressWarnings("unchecked")
        Map<String, Object> vars = body.get("vars") instanceof Map
                ? (Map<String, Object>) body.get("vars") : Map.of();

        if (templateCode == null || templateCode.isBlank()) {
            // 无模板时按直发处理，便于前端"测试通知"这类场景
            return R.ok(notificationService.sendDirect(
                    str(body.get("msgType")) == null ? "SYSTEM" : str(body.get("msgType")),
                    str(body.get("title")) == null ? "系统通知" : str(body.get("title")),
                    str(body.get("content")) == null ? "" : str(body.get("content")),
                    null, receiverIds));
        }
        return R.ok(notificationService.sendByTemplate(templateCode, str(body.get("msgType")),
                receiverIds, channels, vars));
    }

    /** 内部探活：确认 WS 连接数与实例状态，供运维与演示查看 */
    @GetMapping("/internal/stats")
    public R<Map<String, Object>> stats(
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (token == null || !token.equals(props.getSend().getInternalToken())) {
            throw new BizException(ErrorCode.INTERNAL_TOKEN_INVALID);
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("service", "notification-service");
        out.put("port", 8087);
        return R.ok(out);
    }

    private long currentUser(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "缺少 X-User-Id，网关未透传用户身份");
        }
        try {
            return Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "X-User-Id 不是合法用户 id");
        }
    }

    private String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private List<Long> toLongList(Object v) {
        List<Long> out = new java.util.ArrayList<>();
        if (v instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Number n) {
                    out.add(n.longValue());
                } else if (o != null) {
                    try {
                        out.add(Long.parseLong(String.valueOf(o).trim()));
                    } catch (NumberFormatException ignore) {
                        // 非法项跳过，不让一个脏 id 导致整批发送失败
                    }
                }
            }
        }
        return out;
    }

    private List<String> toStringList(Object v) {
        List<String> out = new java.util.ArrayList<>();
        if (v instanceof List<?> list) {
            for (Object o : list) {
                if (o != null) {
                    out.add(String.valueOf(o).trim().toUpperCase());
                }
            }
        }
        return out;
    }
}
