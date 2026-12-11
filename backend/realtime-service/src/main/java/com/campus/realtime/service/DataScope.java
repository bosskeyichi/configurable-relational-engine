package com.campus.realtime.service;

import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.domain.WarningEventRow;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 数据范围过滤（ADR-06，项目负责人确认 Q-C2 的 L3 落点）。
 *
 * <p>网关注入 {@code X-User-Scope}，形态 {@code ALL | COLLEGE:12 | CLASS:301 | SELF}，
 * 同时注入 {@code X-User-Id} / {@code X-User-Roles}。本类只做<b>服务层</b>过滤：
 * 网关的路径级校验（L1）与权限点（L2）已在上游完成。</p>
 *
 * <p>越权<b>返回 403/30002 而非空列表</b>（架构 §9.2：「不返回空列表，避免歧义」）。</p>
 */
@Component
public class DataScope {

    private static final Logger log = LoggerFactory.getLogger(DataScope.class);

    /**
     * @param userId    账号主键（sys_user.id），用于「谁能操作这条记录」
     * @param studentId 学号（sys_user.student_id），用于「这条预警属于谁」
     *
     * <p>两个 ID 必须分开：预警表的 {@code student_id} 存的是学号（20210001），
     * 而账号主键是 1。混用会让 SELF 范围的学生永远查不到自己的预警——
     * 大屏「学业预警列表」空着，KPI 却写着 62 条，同一屏两个数字互相否定。
     */
    public record Scope(String type, Long value, long userId, long studentId, String roles) {
        public boolean isAll() {
            return "ALL".equalsIgnoreCase(type);
        }

        /**
         * 列表查询的 classId 收敛：CLASS 范围强制本班；其他范围沿用入参。
         *
         * @throws BizException 30002 当 CLASS 范围请求了他班数据
         */
        public Long effectiveClassId(Long requested) {
            if ("CLASS".equalsIgnoreCase(type)) {
                if (requested != null && !requested.equals(value)) {
                    throw new BizException(ErrorCode.SCOPE_FORBIDDEN, "辅导员仅可查看本班预警");
                }
                return value;
            }
            return requested;
        }

        /** SELF 范围强制本人；其他沿用入参。 */
        public Long effectiveStudentId(Long requested) {
            if ("SELF".equalsIgnoreCase(type)) {
                long selfId = studentId != 0L ? studentId : userId;
                if (requested != null && requested != selfId) {
                    throw new BizException(ErrorCode.SCOPE_FORBIDDEN, "学生仅可查看本人数据");
                }
                return selfId;
            }
            return requested;
        }
    }

    /** 解析网关注入的身份头；无头时（直连/演示）回退为 ADMIN-ALL 并打日志。 */
    public Scope resolve(HttpServletRequest request) {
        String scopeHeader = request.getHeader("X-User-Scope");
        String uidHeader = request.getHeader("X-User-Id");
        String roles = request.getHeader("X-User-Roles");
        long uid = parseLong(uidHeader, 0L);
        // 学号单独读：X-User-Id 是账号主键，预警表的 student_id 是学号，两者不同域
        long sid = parseLong(request.getHeader("X-User-Student-Id"), 0L);
        if (scopeHeader == null || scopeHeader.isBlank()) {
            log.debug("缺少 X-User-Scope（直连演示模式），按 ALL 处理 uid={}", uid);
            return new Scope("ALL", null, uid, sid, roles == null ? "ADMIN" : roles);
        }
        String[] parts = scopeHeader.split(":", 2);
        String type = parts[0].trim().toUpperCase();
        Long value = parts.length > 1 ? parseLong(parts[1].trim(), null) : null;
        return new Scope(type, value, uid, sid, roles);
    }

    public long userId(HttpServletRequest request) {
        long uid = parseLong(request.getHeader("X-User-Id"), 0L);
        return uid == 0L ? 0L : uid;
    }

    /** 单条数据可见性校验（详情/跟进/关闭接口用）。 */
    public void assertVisible(HttpServletRequest request, WarningEventRow row) {
        Scope scope = resolve(request);
        if (scope.isAll()) {
            return;
        }
        if ("CLASS".equalsIgnoreCase(scope.type)) {
            if (row.getClassId() == null || !row.getClassId().equals(scope.value)) {
                throw new BizException(ErrorCode.SCOPE_FORBIDDEN, "越权访问非本班预警");
            }
            return;
        }
        if ("SELF".equalsIgnoreCase(scope.type)) {
            long selfId = scope.studentId() != 0L ? scope.studentId() : scope.userId();
            if (row.getStudentId() == null || row.getStudentId() != selfId) {
                throw new BizException(ErrorCode.SCOPE_FORBIDDEN, "越权访问他人预警");
            }
            return;
        }
        // COLLEGE：教师范围按所授课程，预警表无 teacher_id 维度，此处保守放行（由列表接口按 classId 收敛）
    }

    private static long parseLong(String s, long dft) {
        try {
            return s == null ? dft : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return dft;
        }
    }

    private static Long parseLong(String s, Long dft) {
        try {
            return s == null ? dft : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return dft;
        }
    }
}
