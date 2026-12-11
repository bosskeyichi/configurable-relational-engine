package com.campus.common.web;

import com.campus.common.api.ErrorCode;
import com.campus.common.auth.DataScope;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.exception.BizException;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * L3 数据范围切面（ADR-06 / 项目负责人确认 Q-C2）：把 X-User-Scope 翻译成 SQL 过滤条件。
 *
 * <p>ALL → 无条件；COLLEGE:x → dept_id=x；CLASS:x → class_id=x；SELF → 自身 ID。
 * 教师（TEACHER）额外走授课范围解析，见 {@link TeachingScopeResolver}。
 */
@Aspect
public class DataScopeAspect {

    private static final Logger log = LoggerFactory.getLogger(DataScopeAspect.class);

    private final TeachingScopeResolver teachingScopeResolver;
    private final SelfIdResolver selfIdResolver;

    public DataScopeAspect(TeachingScopeResolver teachingScopeResolver) {
        this(teachingScopeResolver, SelfIdResolver.DEFAULT);
    }

    public DataScopeAspect(TeachingScopeResolver teachingScopeResolver, SelfIdResolver selfIdResolver) {
        this.teachingScopeResolver = teachingScopeResolver;
        this.selfIdResolver = selfIdResolver == null ? SelfIdResolver.DEFAULT : selfIdResolver;
    }

    @Around("@annotation(dataScopeFilter)")
    public Object applyScope(ProceedingJoinPoint pjp, DataScopeFilter dataScopeFilter) throws Throwable {
        UserPrincipal principal = UserContext.get();
        if (principal == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        DataScopeCondition condition = findCondition(pjp.getArgs());
        if (condition == null) {
            throw new IllegalStateException("@DataScopeFilter 方法必须包含 DataScopeCondition 参数: "
                    + pjp.getSignature().toShortString());
        }
        fill(condition, principal, dataScopeFilter);
        return pjp.proceed();
    }

    /** 依据身份填充条件，独立成方法便于单测。 */
    public void fill(DataScopeCondition condition, UserPrincipal principal, DataScopeFilter filter) {
        DataScope scope = principal.getScope();
        if (scope == null) {
            throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN, "数据范围缺失");
        }
        switch (scope.getType()) {
            case ALL -> condition.setUnrestricted(true);
            case COLLEGE -> condition.setCollegeId(parseId(scope.getValue()));
            case CLASS -> condition.setClassId(parseId(scope.getValue()));
            case SELF -> {
                if (filter != null && !filter.selfSupported()) {
                    throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN, "当前角色不支持该查询");
                }
                // SELF 条件必须是业务主键（学生=学号），不是 auth 的自增 id
                condition.setSelfId(selfIdResolver.resolve(principal));
            }
            default -> throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN, "未知数据范围");
        }
        // 教师：契约 §2.7 要求限定「所授课程的学生集合」，与院系范围叠加（取交集）
        if (principal.hasRole("TEACHER")) {
            condition.setTeachingStudentIds(teachingScopeResolver.resolveStudentIds(principal));
        }
        log.debug("数据范围 => {}", describe(condition));
    }

    private static String describe(DataScopeCondition c) {
        return "ALL=" + c.isUnrestricted() + ",college=" + c.getCollegeId() + ",class=" + c.getClassId()
                + ",self=" + c.getSelfId() + ",teaching=" + (c.getTeachingStudentIds() == null
                ? "n/a" : c.getTeachingStudentIds().size());
    }

    private static Long parseId(String value) {
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN, "数据范围取值非数字: " + value);
        }
    }

    private static DataScopeCondition findCondition(Object[] args) {
        for (Object arg : args) {
            if (arg instanceof DataScopeCondition c) {
                return c;
            }
        }
        return null;
    }
}