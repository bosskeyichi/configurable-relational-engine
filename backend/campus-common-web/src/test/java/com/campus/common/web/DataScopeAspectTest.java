package com.campus.common.web;

import com.campus.common.api.ErrorCode;
import com.campus.common.auth.DataScope;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * L3 数据范围切面（ADR-06）：X-User-Scope → SQL 过滤条件。四人四色的默认范围必须与项目负责人确认 Q-C2 一致。
 */
class DataScopeAspectTest {

    private DataScopeAspect aspect;

    @BeforeEach
    void setUp() {
        aspect = new DataScopeAspect(principal -> null);
    }

    private static UserPrincipal user(String role, DataScope scope) {
        return new UserPrincipal(10001L, "acc", "name", List.of(role), List.of(), scope);
    }

    @Test
    @DisplayName("管理员 ALL：无附加条件")
    void adminAll() {
        DataScopeCondition c = DataScopeCondition.empty();
        aspect.fill(c, user("ADMIN", DataScope.ALL), null);
        assertThat(c.isUnrestricted()).isTrue();
        assertThat(c.getClassId()).isNull();
    }

    @Test
    @DisplayName("辅导员 CLASS:301：拼接 class_id=301")
    void counselorClass() {
        DataScopeCondition c = DataScopeCondition.empty();
        aspect.fill(c, user("COUNSELOR", DataScope.clazz("301")), null);
        assertThat(c.isUnrestricted()).isFalse();
        assertThat(c.getClassId()).isEqualTo(301L);
    }

    @Test
    @DisplayName("教师 COLLEGE:1：拼接 dept_id=1")
    void teacherCollege() {
        DataScopeCondition c = DataScopeCondition.empty();
        aspect.fill(c, user("TEACHER", DataScope.college("1")), null);
        assertThat(c.getCollegeId()).isEqualTo(1L);
    }

    @Test
    @DisplayName("学生 SELF：拼自身 ID；不允许 SELF 的查询直接 403")
    void studentSelf() {
        DataScopeCondition c = DataScopeCondition.empty();
        aspect.fill(c, user("STUDENT", DataScope.SELF), null);
        assertThat(c.getSelfId()).isEqualTo(10001L);

        DataScopeFilter noSelf = annotation(false);
        assertThatThrownBy(() -> aspect.fill(DataScopeCondition.empty(), user("STUDENT", DataScope.SELF), noSelf))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .isEqualTo(ErrorCode.DATA_SCOPE_FORBIDDEN));
    }

    @Test
    @DisplayName("教师叠加授课集合过滤（契约 §2.7）")
    void teacherTeachingFilter() {
        DataScopeAspect teacherAspect = new DataScopeAspect(principal -> Set.of(20210001L, 20210002L));
        DataScopeCondition c = DataScopeCondition.empty();
        teacherAspect.fill(c, user("TEACHER", DataScope.college("1")), null);
        assertThat(c.hasTeachingFilter()).isTrue();
        assertThat(c.getTeachingStudentIds()).containsExactlyInAnyOrder(20210001L, 20210002L);
    }

    @Test
    @DisplayName("范围取值非数字按越权处理")
    void nonNumericScope() {
        assertThatThrownBy(() -> aspect.fill(DataScopeCondition.empty(),
                user("COUNSELOR", DataScope.clazz("abc")), null))
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .isEqualTo(ErrorCode.DATA_SCOPE_FORBIDDEN));
    }

    @Test
    @DisplayName("无身份上下文时 require 抛 401")
    void requireWithoutContext() {
        assertThatThrownBy(UserContext::require)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
    }

    private static DataScopeFilter annotation(boolean selfSupported) {
        return new DataScopeFilter() {
            @Override
            public Class<java.lang.annotation.Annotation> annotationType() {
                return null;
            }

            @Override
            public boolean selfSupported() {
                return selfSupported;
            }
        };
    }
}
