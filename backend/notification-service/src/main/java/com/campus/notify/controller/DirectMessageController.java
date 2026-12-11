package com.campus.notify.controller;

import com.campus.notify.common.BizException;
import com.campus.notify.common.ErrorCode;
import com.campus.notify.common.R;
import com.campus.notify.service.DirectMessageService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * 点对点消息接口（站内私信）。
 *
 * <p>身份与场景都取自网关注入的请求头：{@code X-User-Id} 是账号主键，
 * {@code X-User-Scene} 是所属业务场景。三场景通讯录彼此隔离——校园的张三
 * 和企业的张三是两个不同的人，消息不能串场。
 *
 * <p>为什么不复用 {@code /api/notify/messages}：那个是「系统发给某人」的
 * 单向通知（预警、审批结果），语义与查询方式都不同（按接收者分页 vs 按对话分页）。
 * 混在一起会让两边的分页与未读口径互相干扰。
 */
@RestController
@RequestMapping("/api/notify/dm")
public class DirectMessageController {

    /** 没有绑定场景（管理员/运维）时用的默认场景，与图服务一致。 */
    private static final String DEFAULT_SCENE = "campus";

    private final DirectMessageService service;

    public DirectMessageController(DirectMessageService service) {
        this.service = service;
    }

    /** 发送消息。 */
    @PostMapping
    public R<Map<String, Object>> send(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Name", required = false) String userName,
            @RequestHeader(value = "X-User-Scene", required = false) String scene) {
        long selfId = requireUser(userId);
        long receiverId = toLong(body.get("receiverId"), "receiverId");
        String receiverName = body.get("receiverName") == null ? null : String.valueOf(body.get("receiverName"));
        String content = body.get("content") == null ? null : String.valueOf(body.get("content"));
        return R.ok(service.send(scene(scene), selfId, decode(userName), receiverId, receiverName, content));
    }

    /** 与某人的对话（双向，按时间倒序）。 */
    @GetMapping
    public R<List<Map<String, Object>>> conversation(
            @RequestParam long peerId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Scene", required = false) String scene) {
        return R.ok(service.conversation(scene(scene), requireUser(userId), peerId, page, size));
    }

    /** 会话列表（每个对端最后一条 + 未读数）。 */
    @GetMapping("/conversations")
    public R<List<Map<String, Object>>> conversations(
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Scene", required = false) String scene) {
        return R.ok(service.conversations(scene(scene), requireUser(userId)));
    }

    /** 把某个对端发来的未读标记为已读。 */
    @PostMapping("/read")
    public R<Map<String, Object>> read(
            @RequestParam long peerId,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Scene", required = false) String scene) {
        int n = service.markRead(scene(scene), requireUser(userId), peerId);
        return R.ok(Map.of("marked", n));
    }

    /** 我的总未读数（页面角标）。 */
    @GetMapping("/unread")
    public R<Map<String, Object>> unread(
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Scene", required = false) String scene) {
        return R.ok(Map.of("unread", service.unreadTotal(scene(scene), requireUser(userId))));
    }

    // ---------------------------------------------------------------- 内部

    private static long requireUser(String header) {
        if (header == null || header.isBlank()) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "缺少用户身份");
        }
        try {
            return Long.parseLong(header.trim());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "用户身份不合法");
        }
    }

    private static String scene(String header) {
        return header == null || header.isBlank() ? DEFAULT_SCENE : header.trim();
    }

    /** 网关注入的中文名是 URL 编码的（HTTP header 按 RFC 7230 是 ASCII）。 */
    private static String decode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return raw;
        }
    }

    private static long toLong(Object v, String field) {
        if (v == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 不能为空");
        }
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 必须是数字");
        }
    }
}
