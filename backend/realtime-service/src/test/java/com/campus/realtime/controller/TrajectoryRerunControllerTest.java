package com.campus.realtime.controller;

import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.config.RealtimeProperties;
import com.campus.realtime.service.TrajectoryWindowRerunService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 轨迹重跑端点鉴权与入参形状（契约 §5.9.1，R-06）。
 *
 * <p>为什么不写 {@code @SpringBootTest}：要验的是"控制器有没有在调 service 之前拦下来"，
 * 起整个上下文会连带拉起 Kafka/H2，失败原因反而与鉴权无关。与
 * {@code AuditControllerAuthTest} 同一取舍。
 *
 * <p>重跑会写告警仓储，属运维动作。两条通道缺一不可：只认令牌会把运维关在门外，
 * 只认 ADMIN 等于把"写告警"发给业务管理员；但也绝不能放开到"登录即可"。
 */
class TrajectoryRerunControllerTest {

    private TrajectoryWindowRerunService service;
    private RealtimeProperties props;
    private TrajectoryRerunController controller;

    @BeforeEach
    void setUp() {
        service = mock(TrajectoryWindowRerunService.class);
        props = new RealtimeProperties();
        props.setInternalToken("test-internal-token");
        controller = new TrajectoryRerunController(service, props);
    }

    private static Map<String, Object> body(String mode) {
        return Map.of("from", "2026-11-27T10:00:00+08:00",
                "to", "2026-11-27T11:00:00+08:00",
                "subjectIds", List.of("CR:1001"),
                "mode", mode);
    }

    // ---------------------------------------------------------------- 鉴权

    @Test
    @DisplayName("R-06 无令牌且无角色头（绕过网关直连）→ 30003，且不调用 service")
    void missingCredentialRejected() {
        BizException e = assertThrows(BizException.class,
                () -> controller.rerun(null, null, body("dry-run")));
        assertEquals(ErrorCode.INTERNAL_TOKEN_INVALID.getCode(), e.getErrorCode().getCode());
        // 拒绝必须发生在重跑之前：不能先算一遍再说不给用
        verify(service, never()).rerun(any());
    }

    @Test
    @DisplayName("R-06 错误令牌同样 30003")
    void wrongTokenRejected() {
        BizException e = assertThrows(BizException.class,
                () -> controller.rerun("wrong-token", null, body("dry-run")));
        assertEquals(ErrorCode.INTERNAL_TOKEN_INVALID.getCode(), e.getErrorCode().getCode());
        verify(service, never()).rerun(any());
    }

    @Test
    @DisplayName("R-06 普通角色（STUDENT/TEACHER/COUNSELOR）无令牌 → 30003，双通道不等于放开给登录用户")
    void nonAdminRoleRejected() {
        for (String roles : new String[]{"STUDENT", "TEACHER", "COUNSELOR", "STUDENT,TEACHER"}) {
            BizException e = assertThrows(BizException.class,
                    () -> controller.rerun(null, roles, body("dry-run")));
            assertEquals(ErrorCode.INTERNAL_TOKEN_INVALID.getCode(), e.getErrorCode().getCode(),
                    "角色 " + roles + " 不应通过");
        }
        verify(service, never()).rerun(any());
    }

    @Test
    @DisplayName("R-06 角色头按词元比对：SUPERADMIN / ADMIN_READONLY 不算 ADMIN")
    void substringRoleIsNotAdmin() {
        for (String roles : new String[]{"SUPERADMIN", "ADMIN_READONLY"}) {
            BizException e = assertThrows(BizException.class,
                    () -> controller.rerun(null, roles, body("dry-run")));
            assertEquals(ErrorCode.INTERNAL_TOKEN_INVALID.getCode(), e.getErrorCode().getCode());
        }
    }

    @Test
    @DisplayName("R-06 未配置内部令牌时一律拒绝（没配不等于放行）")
    void unconfiguredTokenRejectsAll() {
        RealtimeProperties blank = new RealtimeProperties();
        blank.setInternalToken("");
        TrajectoryRerunController c = new TrajectoryRerunController(service, blank);

        BizException e = assertThrows(BizException.class, () -> c.rerun("", null, body("dry-run")));
        assertEquals(ErrorCode.INTERNAL_TOKEN_INVALID.getCode(), e.getErrorCode().getCode());
        // 但 ADMIN 角色仍应可用：令牌没配不该把管理员也一起关掉
        when(service.rerun(any())).thenReturn(Map.of("scanned", 0));
        assertNotNull(c.rerun(null, "ADMIN", body("dry-run")));
    }

    @Test
    @DisplayName("R-06 正确令牌放行；ADMIN 角色放行")
    void validCredentialsAllowed() {
        when(service.rerun(any())).thenReturn(Map.of("scanned", 1));

        assertEquals(0, controller.rerun("test-internal-token", null, body("dry-run")).getCode());
        assertEquals(0, controller.rerun(null, "ADMIN", body("dry-run")).getCode());
        assertEquals(0, controller.rerun(null, "STUDENT,ADMIN", body("dry-run")).getCode());
    }

    // ---------------------------------------------------------------- 入参

    @Test
    @DisplayName("时间接受带偏移与 Z 结尾两种写法（照文档写的请求必须能用）")
    void acceptsBothInstantFormats() {
        when(service.rerun(any())).thenReturn(Map.of("scanned", 0));

        assertNotNull(controller.rerun("test-internal-token", null,
                Map.of("from", "2026-11-27T10:00:00+08:00", "to", "2026-11-27T11:00:00Z")));
        assertNotNull(controller.rerun("test-internal-token", null,
                Map.of("from", "2026-11-27T02:00:00Z", "to", "2026-11-27T03:00:00Z")));
    }

    @Test
    @DisplayName("缺 from / to 或格式不对 → 10001，不落到「窗口为空」的静默结果")
    void invalidInstantRejected() {
        BizException e1 = assertThrows(BizException.class,
                () -> controller.rerun("test-internal-token", null, Map.of("to", "2026-11-27T11:00:00Z")));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e1.getErrorCode().getCode());

        BizException e2 = assertThrows(BizException.class,
                () -> controller.rerun("test-internal-token", null,
                        Map.of("from", "2026/11/27 10:00", "to", "2026-11-27T11:00:00Z")));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e2.getErrorCode().getCode());
    }

    @Test
    @DisplayName("mode 缺省按 dry-run：不传就写库的接口一被误调就是数据污染")
    void modeDefaultsToDryRun() {
        when(service.rerun(any())).thenAnswer(inv -> {
            TrajectoryWindowRerunService.Request r = inv.getArgument(0);
            return Map.of("mode", r.mode() == null ? "dry-run" : r.mode());
        });

        Map<String, Object> data = controller.rerun("test-internal-token", null,
                Map.of("from", "2026-11-27T10:00:00Z", "to", "2026-11-27T11:00:00Z")).getData();
        assertEquals("dry-run", data.get("mode"));
    }

    @Test
    @DisplayName("tenantId 缺省为 default，显式传入则原样透传")
    void tenantDefaultsAndPassesThrough() {
        when(service.rerun(any())).thenAnswer(inv -> {
            TrajectoryWindowRerunService.Request r = inv.getArgument(0);
            return Map.of("tenantId", r.tenantId());
        });

        assertEquals("default", controller.rerun("test-internal-token", null,
                Map.of("from", "2026-11-27T10:00:00Z", "to", "2026-11-27T11:00:00Z"))
                .getData().get("tenantId"));
        assertEquals("t2", controller.rerun("test-internal-token", null,
                Map.of("from", "2026-11-27T10:00:00Z", "to", "2026-11-27T11:00:00Z", "tenantId", "t2"))
                .getData().get("tenantId"));
    }

    @Test
    @DisplayName("围栏字段缺失或非数字 → 10001，不静默当成「无围栏」")
    void malformedFenceRejected() {
        BizException e1 = assertThrows(BizException.class,
                () -> controller.rerun("test-internal-token", null,
                        Map.of("from", "2026-11-27T10:00:00Z", "to", "2026-11-27T11:00:00Z",
                                "fences", List.of(Map.of("centerLng", 116.4, "centerLat", 39.9, "radiusM", 500)))));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e1.getErrorCode().getCode());

        BizException e2 = assertThrows(BizException.class,
                () -> controller.rerun("test-internal-token", null,
                        Map.of("from", "2026-11-27T10:00:00Z", "to", "2026-11-27T11:00:00Z",
                                "fences", List.of(Map.of("fenceCode", "GF_A", "centerLng", "abc",
                                        "centerLat", 39.9, "radiusM", 500)))));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e2.getErrorCode().getCode());
    }

    @Test
    @DisplayName("围栏按告警出参的字段名解析，可直接把一条历史告警的 geofence 块贴回来")
    void fenceParsedFromAlertShape() {
        when(service.rerun(any())).thenAnswer(inv -> {
            TrajectoryWindowRerunService.Request r = inv.getArgument(0);
            return Map.of("fenceCode", r.fences().get(0).fenceCode(), "radiusM", r.fences().get(0).radiusM());
        });

        Map<String, Object> data = controller.rerun("test-internal-token", null,
                Map.of("from", "2026-11-27T10:00:00Z", "to", "2026-11-27T11:00:00Z",
                        "fences", List.of(Map.of("fenceCode", "GF_CBD_A", "centerLng", 116.4012,
                                "centerLat", 39.9099, "radiusM", 800)))).getData();
        assertEquals("GF_CBD_A", data.get("fenceCode"));
        assertEquals(800.0, data.get("radiusM"));
    }

    @Test
    @DisplayName("subjectIds 支持数组与逗号串两种写法（运维脚本常用后者）")
    void subjectIdsAcceptedAsListOrCsv() {
        when(service.rerun(any())).thenAnswer(inv -> {
            TrajectoryWindowRerunService.Request r = inv.getArgument(0);
            return Map.of("subjects", r.subjectIds());
        });

        assertEquals(List.of("CR:1001", "CR:1002"), controller.rerun("test-internal-token", null,
                Map.of("from", "2026-11-27T10:00:00Z", "to", "2026-11-27T11:00:00Z",
                        "subjectIds", "CR:1001, CR:1002")).getData().get("subjects"));
    }

    @Test
    @DisplayName("内联轨迹点：at 支持带偏移与 Z，lng/lat 必填且为数字")
    void inlineSamplesParsed() {
        when(service.rerun(any())).thenAnswer(inv -> {
            TrajectoryWindowRerunService.Request r = inv.getArgument(0);
            return Map.of("samples", r.samples().get("CR:1001").size());
        });

        Map<String, Object> data = controller.rerun("test-internal-token", null, Map.of(
                "from", "2026-11-27T10:00:00Z", "to", "2026-11-27T11:00:00Z",
                "samples", Map.of("CR:1001", List.of(
                        Map.of("at", "2026-11-27T10:00:00+08:00", "lng", 116.4012, "lat", 39.9099),
                        Map.of("at", "2026-11-27T02:02:00Z", "lng", 116.4012, "lat", 39.9099, "speedMps", 3.4)))))
                .getData();
        assertEquals(2, data.get("samples"));
    }

    @Test
    @DisplayName("内联点非法：缺 at、经纬度非数字一律 10001，不静默丢点")
    void malformedInlineSamplesRejected() {
        BizException e1 = assertThrows(BizException.class, () -> controller.rerun("test-internal-token", null,
                Map.of("from", "2026-11-27T10:00:00Z", "to", "2026-11-27T11:00:00Z",
                        "samples", Map.of("CR:1001", List.of(Map.of("lng", 116.4, "lat", 39.9))))));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e1.getErrorCode().getCode());

        BizException e2 = assertThrows(BizException.class, () -> controller.rerun("test-internal-token", null,
                Map.of("from", "2026-11-27T10:00:00Z", "to", "2026-11-27T11:00:00Z",
                        "samples", Map.of("CR:1001", List.of(
                                Map.of("at", "2026-11-27T10:00:00Z", "lng", "abc", "lat", 39.9))))));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), e2.getErrorCode().getCode());
    }

    @Test
    @DisplayName("端点自述：路径与鉴权口径写死在类里，避免前端误按其它路径接入")
    void endpointSelfDescription() {
        Map<String, Object> info = TrajectoryRerunController.describe();
        assertEquals("POST /api/realtime/trajectory/rerun", info.get("endpoint"));
        assertTrue(String.valueOf(info.get("auth")).contains("X-Internal-Token"));
    }
}
