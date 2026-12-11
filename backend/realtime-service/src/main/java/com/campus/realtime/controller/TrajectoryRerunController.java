package com.campus.realtime.controller;

import com.campus.realtime.common.ApiResponse;
import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.common.TenantContext;
import com.campus.realtime.config.RealtimeProperties;
import com.campus.realtime.core.rule.TrajectoryWarningCandidate;
import com.campus.realtime.service.TrajectoryWindowRerunService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轨迹告警按时间窗重跑（契约 §5.9.1，内部端点）。
 *
 * <h3>为什么是 {@code /api/realtime/trajectory/rerun} 而不是 {@code /api/graph/admin/replay-window}</h3>
 * 重跑要读的是本服务的告警仓储（{@code warning_event}），要写的也是它。挂在 graph-service
 * 下面会让"图服务写实时库"成为一条新链路，而 ADR-07 定的写者边界正是为了不让这种事发生。
 * 契约 §5.9.1 已经把路径冻结在 realtime-service 上，实现按契约走。
 *
 * <h3>鉴权：内部令牌或 ADMIN 角色，与 {@code /api/graph/admin/**} 同档</h3>
 * 重跑会写告警仓储，属运维动作。两条通道缺一不可：
 * <ul>
 *   <li>只认内部令牌会把运维自己关在门外——用管理员账号手工触发会全部失败；</li>
 *   <li>只认 ADMIN 则等于把"写告警"的权限发给业务管理员，且运维脚本必须伪造用户身份。</li>
 * </ul>
 * 但也不放开到"登录即可"：普通用户不在通道内。
 *
 * <p>{@code X-User-Roles} 由网关注入并会被网关清空重写，客户端伪造无效；绕过网关直连时
 * 没有该头，只能走令牌通道——与 {@code GraphAdminController.check} 同一套判定。
 *
 * <h3>dry-run 也校验令牌</h3>
 * 预演要读全窗口的告警明细，且与 apply 只差一个参数。按路径分权比按参数分权安全：
 * 一次参数写错就不该有权限直接写库。
 */
@RestController
@RequestMapping("/api/realtime/trajectory")
public class TrajectoryRerunController {

    /** 管理端双通道里"角色通道"要求的角色码。 */
    private static final String ADMIN_ROLE = "ADMIN";

    private final TrajectoryWindowRerunService rerunService;
    private final RealtimeProperties props;

    public TrajectoryRerunController(TrajectoryWindowRerunService rerunService, RealtimeProperties props) {
        this.rerunService = rerunService;
        this.props = props;
    }

    /**
     * 按时间窗重跑。
     *
     * <p>入参：{@code {from, to, subjectIds?, ruleCodes?, fences?, mode?, tenantId?}}。
     * {@code mode} 缺省 {@code dry-run}——默认写库的接口一旦被误调就是数据污染。
     *
     * @param tenantId 目标租户；缺省 default。跨租户重跑必须显式传，
     *                 不接受从 X-Tenant-Id 头静默推断（那个头是给普通请求用的，
     *                 运维动作的作用域必须写在参数里，便于审计留痕）
     */
    @PostMapping("/rerun")
    public ApiResponse<Map<String, Object>> rerun(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles,
            @RequestBody(required = false) Map<String, Object> body) {
        check(token, userRoles);

        Instant from = parseInstant(body, "from");
        Instant to = parseInstant(body, "to");
        String tenantId = asText(body, "tenantId");
        Map<String, Object> data = rerunService.rerun(new TrajectoryWindowRerunService.Request(
                from, to,
                asList(body, "subjectIds"),
                asList(body, "ruleCodes"),
                asFences(body),
                asText(body, "mode"),
                tenantId == null || tenantId.isBlank() ? TenantContext.DEFAULT : tenantId.trim(),
                asSamples(body)));
        return ApiResponse.ok(data);
    }

    /**
     * 双通道鉴权。
     *
     * <p>内部令牌未配置时一律拒绝，与网关侧"没配不等于放行"同一口径：
     * 空串放行等于把这条写接口变成匿名接口，而配置缺失在生产上是个必须当场暴露的问题。
     */
    private void check(String token, String userRoles) {
        if (hasAdminRole(userRoles)) {
            return;
        }
        String expected = props.getInternalToken();
        if (expected == null || expected.isBlank()) {
            throw new BizException(ErrorCode.INTERNAL_TOKEN_INVALID, "服务未配置内部令牌，拒绝访问");
        }
        if (token == null || !token.equals(expected)) {
            throw new BizException(ErrorCode.INTERNAL_TOKEN_INVALID);
        }
    }

    /** 角色头是逗号分隔的角色码，按词元比对，不做子串匹配（避免 SUPERADMIN 被误判）。 */
    private static boolean hasAdminRole(String userRoles) {
        if (userRoles == null || userRoles.isBlank()) {
            return false;
        }
        for (String role : userRoles.split(",")) {
            if (ADMIN_ROLE.equals(role.trim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 时间解析：接受 ISO-8601 带偏移（契约 §5.9.1 的写法）与纯 UTC {@code Z} 结尾两种。
     *
     * <p>不用 {@code Instant.parse} 一把梭：前端与运维脚本常带 {@code +08:00}，
     * 只认 Z 会让"照文档写的请求"失败。
     */
    private static Instant parseInstant(Map<String, Object> body, String key) {
        String text = asText(body, key);
        if (text == null || text.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, key + " 必填");
        }
        try {
            return OffsetDateTime.parse(text.trim()).toInstant();
        } catch (DateTimeParseException ignored) {
            // 落到下面按 Instant 再试一次，错误信息里带上原值
        }
        try {
            return Instant.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    key + " 需为 ISO-8601 时刻（如 2026-11-27T10:00:00+08:00），收到 " + text);
        }
    }

    private static String asText(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static List<String> asList(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item).trim());
                }
            }
            return out;
        }
        if (value instanceof String text && !text.isBlank()) {
            List<String> out = new ArrayList<>();
            for (String part : text.split(",")) {
                if (!part.isBlank()) {
                    out.add(part.trim());
                }
            }
            return out;
        }
        return List.of();
    }

    /**
     * 解析围栏列表。
     *
     * <p>字段名与告警出参里的 {@code geofence} 一致（{@code fenceCode/centerLng/centerLat/radiusM}），
     * 运维可以直接把一条历史告警的围栏块贴回来复算，不用换算字段。
     */
    private static List<TrajectoryWarningCandidate.Geofence> asFences(Map<String, Object> body) {
        Object value = body == null ? null : body.get("fences");
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<TrajectoryWarningCandidate.Geofence> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "fences 每项必须是对象");
            }
            String fenceCode = map.get("fenceCode") == null ? null : String.valueOf(map.get("fenceCode"));
            if (fenceCode == null || fenceCode.isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "fences[].fenceCode 必填");
            }
            out.add(new TrajectoryWarningCandidate.Geofence(fenceCode,
                    toDouble(map.get("centerLng"), "fences[].centerLng"),
                    toDouble(map.get("centerLat"), "fences[].centerLat"),
                    toDouble(map.get("radiusM"), "fences[].radiusM")));
        }
        return out;
    }

    /**
     * 解析内联轨迹点：{@code samples: {"CR:1001": [{at, lng, lat, speedMps?}, ...]}}。
     *
     * <p>为什么允许把点带进请求：重跑的另一半用途是"阈值改了，拿同一段真实轨迹复算会多报还是少报"，
     * 那段轨迹往往来自标注文件或离线导出，本服务没有轨迹时序表。不接受内联点，
     * 这个用途就只能让运维先搭一套存储，成本远高于功能本身。
     *
     * <p>字段校验从严：{@code at} 解析失败或经纬度越界一律 10001，不静默丢点——
     * 丢一个点会改变隐含速度，进而改变判定结果，而结果看起来仍然"正常返回"。
     */
    private static Map<String, List<com.campus.realtime.core.rule.TrajectorySample>> asSamples(
            Map<String, Object> body) {
        Object value = body == null ? null : body.get("samples");
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, List<com.campus.realtime.core.rule.TrajectorySample>> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String subjectId = String.valueOf(entry.getKey());
            if (!(entry.getValue() instanceof List<?> points)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "samples[" + subjectId + "] 必须是数组");
            }
            List<com.campus.realtime.core.rule.TrajectorySample> track = new ArrayList<>();
            for (Object raw : points) {
                if (!(raw instanceof Map<?, ?> p)) {
                    throw new BizException(ErrorCode.PARAM_INVALID, "samples[" + subjectId + "][] 必须是对象");
                }
                track.add(new com.campus.realtime.core.rule.TrajectorySample(
                        parsePointInstant(p.get("at"), subjectId),
                        toDouble(p.get("lng"), "samples[" + subjectId + "].lng"),
                        toDouble(p.get("lat"), "samples[" + subjectId + "].lat"),
                        p.get("speedMps") == null ? null
                                : toDouble(p.get("speedMps"), "samples[" + subjectId + "].speedMps")));
            }
            out.put(subjectId, track);
        }
        return out;
    }

    private static Instant parsePointInstant(Object value, String subjectId) {
        String text = value == null ? null : String.valueOf(value);
        if (text == null || text.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "samples[" + subjectId + "][].at 必填");
        }
        try {
            return OffsetDateTime.parse(text.trim()).toInstant();
        } catch (DateTimeParseException ignored) {
            // 落到下面按 Instant 再试一次
        }
        try {
            return Instant.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "samples[" + subjectId + "][].at 需为 ISO-8601 时刻，收到 " + text);
        }
    }

    private static double toDouble(Object value, String field) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof String s && !s.isBlank()) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                // 落到下面统一报错，错误信息带上字段名
            }
        }
        throw new BizException(ErrorCode.PARAM_INVALID, field + " 必须为数字");
    }

    /** 供健康自检与文档引用的端点清单（不在契约内，避免误接入）。 */
    static Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("endpoint", "POST /api/realtime/trajectory/rerun");
        m.put("auth", "X-Internal-Token 或 ADMIN");
        m.put("mode", "dry-run | apply（缺省 dry-run）");
        return m;
    }
}
