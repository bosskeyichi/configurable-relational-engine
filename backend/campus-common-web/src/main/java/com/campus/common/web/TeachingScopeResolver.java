package com.campus.common.web;

import com.campus.common.auth.UserPrincipal;

import java.util.Set;

/**
 * 教师「所授课程学生集合」解析（契约 §2.7）。
 *
 * <p>权威来源是 data-service 的授课关系；T4a 阶段 data-service 尚未交付，
 * 默认实现见 {@code DeptTeachingScopeResolver}（按院系收敛，属已知放宽项 RISK-SCOPE-01）。
 */
public interface TeachingScopeResolver {

    /**
     * @return 该教师可见的学生 ID 集合；{@code null} 表示不做授课范围过滤
     */
    Set<Long> resolveStudentIds(UserPrincipal principal);
}
