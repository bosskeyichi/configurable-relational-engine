package com.campus.notify.controller;

import com.campus.notify.common.BizException;
import com.campus.notify.common.ErrorCode;
import com.campus.notify.common.R;
import com.campus.notify.service.FriendService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
 * 好友关系接口：列表、搜索、添加、删除。
 *
 * <p>场景隔离由网关注入的 {@code X-User-Scene} 决定：企业员工搜不到校园学生。
 * 管理员进哪个场景就能联系该场景所有人（不落表，动态计算）。
 */
@RestController
@RequestMapping("/api/notify/friends")
public class FriendController {

    private final FriendService service;

    public FriendController(FriendService service) {
        this.service = service;
    }

    /** 好友列表。 */
    @GetMapping
    public R<List<Map<String, Object>>> list(
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Roles", required = false) String roles) {
        return R.ok(service.list(requireUser(userId), role(roles)));
    }

    /**
     * 搜索本场景可加好友的人。
     *
     * @param keyword 账号或姓名，支持部分匹配；留空返回该场景前 50 人
     */
    @GetMapping("/search")
    public R<List<Map<String, Object>>> search(
            @RequestParam(required = false) String keyword,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        return R.ok(service.search(requireUser(userId), keyword));
    }

    /** 加好友（双向，幂等）。 */
    @PostMapping
    public R<Map<String, Object>> add(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        long selfId = requireUser(userId);
        Object raw = body.get("friendId");
        if (raw == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "friendId 不能为空");
        }
        long friendId;
        try {
            friendId = Long.parseLong(String.valueOf(raw));
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "friendId 必须是数字");
        }
        try {
            return R.ok(service.add(selfId, friendId));
        } catch (IllegalArgumentException e) {
            // 业务校验失败（加自己 / 不在当前场景）走 400 而不是 500
            throw new BizException(ErrorCode.PARAM_INVALID, e.getMessage());
        }
    }

    /** 删好友（双向）。 */
    @DeleteMapping("/{friendId}")
    public R<Map<String, Object>> remove(
            @PathVariable long friendId,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        return R.ok(service.remove(requireUser(userId), friendId));
    }

    private static long requireUser(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "缺少用户身份");
        }
        try {
            return Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "用户身份格式非法");
        }
    }

    /** 取角色码；多个角色取第一个，够用（只有一个 ADMIN 场景）。 */
    private static String role(String roles) {
        if (roles == null || roles.isBlank()) {
            return "";
        }
        String decoded;
        try {
            decoded = URLDecoder.decode(roles, StandardCharsets.UTF_8);
        } catch (Exception e) {
            decoded = roles;
        }
        return decoded.split(",")[0].trim();
    }
}
