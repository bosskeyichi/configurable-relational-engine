package com.campus.graph.controller;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.common.R;
import com.campus.graph.domain.EventLogRow;
import com.campus.graph.dto.PageResult;
import com.campus.graph.service.AuditService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 审计查询（docs/API契约.md §4.12）。
 *
 * <p><b>鉴权：ADMIN 角色，与前端路由口径一致（第十一轮 U-01）。</b>
 *
 * <p>历史口径是"登录即可"，理由是面板只暴露事件类型、状态、幂等键哈希，没有事件体也没有业务明文。
 * 但前端 {@code web/src/router/index.js} 的审计入口只发给 ADMIN，于是出现"后端放行、前端藏起来"的
 * 分裂：安全边界实际靠前端隐藏，手改 hash 就能进。隐藏不是访问控制，两端口径必须统一到一处。
 *
 * <p>为什么选 ADMIN 而不是放开给学生：审计面板是运维与研发的排障工具，学生看它没有任何使用场景；
 * 统一到 ADMIN 既贴合前端已有路由，也不给学生多开一个口子。
 *
 * <p>角色从网关注入的 {@code X-User-Roles} 读，按逗号分词、按词元比对，不做子串匹配
 * （避免 "SUPERADMIN" 之类被误判）。与 {@link GraphAdminController} 的角色通道同一套判定。
 *
 * <p>四个接口都是只读：不写 event_log、不改图、不改状态机。
 */
@RestController
@RequestMapping("/api/graph/audit")
public class AuditController {

    /** 审计面板要求的角色码。 */
    private static final String ADMIN_ROLE = "ADMIN";

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    /** 汇总：写入成功/处理中/卡死/失败/重复投递 + 同步成功失败 + 按类型明细。 */
    @GetMapping("/summary")
    public R<Map<String, Object>> summary(@RequestHeader(value = "X-User-Roles", required = false) String userRoles,
                                          @RequestParam(required = false) String sceneId,
                                          @RequestParam(required = false) String from,
                                          @RequestParam(required = false) String to) {
        checkAdmin(userRoles);
        return R.ok(auditService.summary(sceneId, from, to));
    }

    /** 事件分页；status 除 APPLIED/FAILED/PENDING 外还接受 stuck。 */
    @GetMapping("/events")
    public R<PageResult<EventLogRow>> events(@RequestHeader(value = "X-User-Roles", required = false) String userRoles,
                                            @RequestParam(required = false) String sceneId,
                                            @RequestParam(required = false) String from,
                                            @RequestParam(required = false) String to,
                                            @RequestParam(required = false) String eventType,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size) {
        checkAdmin(userRoles);
        return R.ok(auditService.events(sceneId, from, to, eventType, status, page, size));
    }

    /** 图同步审计分页。 */
    @GetMapping("/sync")
    public R<PageResult<Map<String, Object>>> sync(@RequestHeader(value = "X-User-Roles", required = false) String userRoles,
                                                   @RequestParam(required = false) String sceneId,
                                                   @RequestParam(required = false) String from,
                                                   @RequestParam(required = false) String to,
                                                   @RequestParam(required = false) String op,
                                                   @RequestParam(required = false) Boolean success,
                                                   @RequestParam(required = false) Integer page,
                                                   @RequestParam(required = false) Integer size) {
        checkAdmin(userRoles);
        return R.ok(auditService.sync(sceneId, from, to, op, success, page, size));
    }

    /** 重复投递明细：按事件类型分组。 */
    @GetMapping("/duplicates")
    public R<Map<String, Object>> duplicates(@RequestHeader(value = "X-User-Roles", required = false) String userRoles,
                                             @RequestParam(required = false) String sceneId,
                                             @RequestParam(required = false) String from,
                                             @RequestParam(required = false) String to) {
        checkAdmin(userRoles);
        return R.ok(auditService.duplicates(sceneId, from, to));
    }

    /**
     * 角色校验。X-User-Roles 由网关注入并会被网关清空重写，客户端伪造该头无效；
     * 绕过网关直连本服务时没有该头，一律拒绝——与网关侧"没配不等于放行"同一口径。
     */
    private static void checkAdmin(String userRoles) {
        if (userRoles == null || userRoles.isBlank()) {
            throw new BizException(ErrorCode.ROLE_FORBIDDEN);
        }
        for (String role : userRoles.split(",")) {
            if (ADMIN_ROLE.equals(role.trim())) {
                return;
            }
        }
        throw new BizException(ErrorCode.ROLE_FORBIDDEN);
    }
}
