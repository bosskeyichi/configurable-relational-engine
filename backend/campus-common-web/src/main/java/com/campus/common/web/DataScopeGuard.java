package com.campus.common.web;

import com.campus.common.api.ErrorCode;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.exception.BizException;

/**
 * 单资源数据范围校验（越权 return 403/30002，而不是返回空列表 —— 契约 §3.3）。
 */
public final class DataScopeGuard {

    private DataScopeGuard() {
    }

    /** 校验「当前用户能否访问该学生」。学生仅本人；辅导员仅本班；教师由授课集合判定；管理员全量。 */
    public static void checkStudent(UserPrincipal principal, long studentId, Long studentClassId,
                                    java.util.Set<Long> teachingStudentIds) {
        checkStudent(principal, studentId, studentClassId, teachingStudentIds, SelfIdResolver.DEFAULT);
    }

    /**
     * 同上，但 SELF 分支用 {@code selfIdResolver} 解析出的业务主键比较。
     *
     * <p>必须这样做的原因：{@code principal.getUserId()} 是 auth 自增 id，
     * 而 {@code studentId} 是学号，两者永不相等，学生查自己会被误判为越权。
     */
    public static void checkStudent(UserPrincipal principal, long studentId, Long studentClassId,
                                    java.util.Set<Long> teachingStudentIds, SelfIdResolver selfIdResolver) {
        if (principal == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        SelfIdResolver resolver = selfIdResolver == null ? SelfIdResolver.DEFAULT : selfIdResolver;
        switch (principal.getScope().getType()) {
            case ALL -> {
                return;
            }
            case SELF -> {
                if (resolver.resolve(principal) != studentId) {
                    throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN);
                }
            }
            case CLASS -> {
                long classId = parse(principal.getScope().getValue());
                if (studentClassId == null || studentClassId != classId) {
                    throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN);
                }
            }
            case COLLEGE -> {
                if (teachingStudentIds != null && !teachingStudentIds.contains(studentId)) {
                    throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN);
                }
            }
            default -> throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN);
        }
    }

    private static long parse(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN);
        }
    }
}