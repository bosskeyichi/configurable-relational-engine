package com.campus.graph.controller;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.service.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 审计面板鉴权口径（第十一轮 U-01 回归防线）。
 *
 * <p>修复前的分裂：后端"登录即可"返回 200 + 数据，前端路由 {@code meta.roles=[ADMIN]} 只给管理员入口。
 * 结果是安全边界实际靠前端隐藏——手改 hash 就能以学生身份看审计页。
 * 隐藏不是访问控制，两端口径必须收尾到一处；这里锁定后端为 ADMIN。
 *
 * <p>为什么不写成 {@code @SpringBootTest}：要验的是"控制器有没有在调 service 之前拦下来"，
 * 起整个上下文会连带拉起 Kafka/H2，失败原因反而与鉴权无关。
 */
class AuditControllerAuthTest {

    private AuditService auditService;
    private AuditController controller;

    @BeforeEach
    void setUp() {
        auditService = mock(AuditService.class);
        controller = new AuditController(auditService);
    }

    @Test
    @DisplayName("无 X-User-Roles 头（绕过网关直连）一律 30001 拒绝")
    void missingRoleHeaderRejected() {
        for (Runnable call : allEndpoints(null)) {
            BizException e = assertThrows(BizException.class, call::run);
            assertEquals(ErrorCode.ROLE_FORBIDDEN.getCode(), e.getCode());
        }
        // 拒绝必须发生在查库之前：不能先查一遍再说不给看
        verify(auditService, never()).summary(any(), any(), any());
        verify(auditService, never()).events(any(), any(), any(), any(), any(), any(), any());
        verify(auditService, never()).sync(any(), any(), any(), any(), anyBoolean(), any(), any());
        verify(auditService, never()).duplicates(any(), any(), any());
    }

    @Test
    @DisplayName("学生/教师/辅导员角色都拒绝，错误码 30001")
    void nonAdminRolesRejected() {
        for (String roles : new String[]{"STUDENT", "TEACHER", "COUNSELOR", "STUDENT,TEACHER"}) {
            for (Runnable call : allEndpoints(roles)) {
                BizException e = assertThrows(BizException.class, call::run);
                assertEquals(ErrorCode.ROLE_FORBIDDEN.getCode(), e.getCode(), "角色 " + roles + " 不应通过");
            }
        }
    }

    @Test
    @DisplayName("ADMIN 角色放行，四个接口都返回数据")
    void adminAllowed() {
        when(auditService.summary(any(), any(), any())).thenReturn(java.util.Map.of());
        when(auditService.events(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new com.campus.graph.dto.PageResult<>(1, 20, 0L, false, java.util.List.of()));
        when(auditService.sync(any(), any(), any(), any(), anyBoolean(), any(), any()))
                .thenReturn(new com.campus.graph.dto.PageResult<>(1, 20, 0L, false, java.util.List.of()));
        when(auditService.duplicates(any(), any(), any())).thenReturn(java.util.Map.of());

        assertNotNull(controller.summary("ADMIN", null, null, null));
        assertNotNull(controller.events("ADMIN", null, null, null, null, null, 1, 20));
        assertNotNull(controller.sync("ADMIN", null, null, null, null, null, 1, 20));
        assertNotNull(controller.duplicates("ADMIN", null, null, null));
    }

    @Test
    @DisplayName("角色头多角色混合时按词元匹配，ADMIN 在其中即放行")
    void adminAmongOtherRolesAllowed() {
        when(auditService.summary(any(), any(), any())).thenReturn(java.util.Map.of());
        assertNotNull(controller.summary("TEACHER, ADMIN", null, null, null));
    }

    @Test
    @DisplayName("角色头按词元比对，SUPERADMIN 之类不被误判为 ADMIN")
    void substringRoleNotAccepted() {
        BizException e = assertThrows(BizException.class,
                () -> controller.summary("SUPERADMIN", null, null, null));
        assertEquals(ErrorCode.ROLE_FORBIDDEN.getCode(), e.getCode());
    }

    private Runnable[] allEndpoints(String roles) {
        return new Runnable[]{
                () -> controller.summary(roles, null, null, null),
                () -> controller.events(roles, null, null, null, null, null, 1, 20),
                () -> controller.sync(roles, null, null, null, null, null, 1, 20),
                () -> controller.duplicates(roles, null, null, null)
        };
    }
}
