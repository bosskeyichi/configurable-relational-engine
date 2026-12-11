package com.campus.auth.support;

import java.util.List;

/**
 * 角色与默认数据范围（ADR-06 / 数据库设计 §2.2）。
 */
public final class RoleCodes {

    public static final String STUDENT = "STUDENT";
    public static final String TEACHER = "TEACHER";
    public static final String COUNSELOR = "COUNSELOR";
    public static final String ADMIN = "ADMIN";

    public static final List<String> ALL = List.of(STUDENT, TEACHER, COUNSELOR, ADMIN);

    private RoleCodes() {
    }

    public static boolean isValid(String roleCode) {
        return roleCode != null && ALL.contains(roleCode.toUpperCase(java.util.Locale.ROOT));
    }

    /** 该角色的默认数据范围（管理员 ALL、辅导员 CLASS 由 scope_value 指定、教师 COLLEGE、学生 SELF）。 */
    public static String defaultScopeType(String roleCode) {
        return switch (roleCode == null ? "" : roleCode.toUpperCase(java.util.Locale.ROOT)) {
            case ADMIN -> "ALL";
            case TEACHER -> "COLLEGE";
            case COUNSELOR -> "CLASS";
            default -> "SELF";
        };
    }

    /** 契约 §1.5 menus 清单（前端路由守卫依赖）。 */
    public static List<String> menuCodes(String roleCode) {
        return switch (roleCode == null ? "" : roleCode.toUpperCase(java.util.Locale.ROOT)) {
            case ADMIN -> List.of("screen", "students", "warnings", "jobs", "users", "export", "ai");
            case COUNSELOR -> List.of("students", "warnings", "ai");
            case TEACHER -> List.of("students", "courses", "ai");
            default -> List.of("profile", "portrait", "recommend", "ai");
        };
    }
}
