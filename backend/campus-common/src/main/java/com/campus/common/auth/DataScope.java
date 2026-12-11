package com.campus.common.auth;

import com.campus.common.api.ErrorCode;
import com.campus.common.exception.BizException;

import java.util.Locale;
import java.util.Objects;

/**
 * 数据范围（ADR-06 / 项目负责人确认 Q-C2）：{@code ALL | COLLEGE:<id> | CLASS:<id> | SELF}。
 */
public final class DataScope {

    public enum Type { ALL, COLLEGE, CLASS, SELF }

    public static final DataScope ALL = new DataScope(Type.ALL, null);
    public static final DataScope SELF = new DataScope(Type.SELF, null);

    private final Type type;
    private final String value;

    private DataScope(Type type, String value) {
        this.type = type;
        this.value = value;
    }

    public static DataScope college(String collegeId) {
        return new DataScope(Type.COLLEGE, requireValue(collegeId));
    }

    public static DataScope clazz(String classId) {
        return new DataScope(Type.CLASS, requireValue(classId));
    }

    /**
     * 解析网关注入的 {@code X-User-Scope}。
     *
     * @throws BizException {@link ErrorCode#DATA_SCOPE_FORBIDDEN} 格式非法
     */
    public static DataScope parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN, "数据范围缺失");
        }
        String text = raw.trim();
        int idx = text.indexOf(':');
        String head = (idx < 0 ? text : text.substring(0, idx)).toUpperCase(Locale.ROOT);
        String tail = idx < 0 ? null : text.substring(idx + 1);
        switch (head) {
            case "ALL":
                return ALL;
            case "SELF":
                return SELF;
            case "COLLEGE":
                return college(tail);
            case "CLASS":
                return clazz(tail);
            default:
                throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN, "未知数据范围: " + raw);
        }
    }

    private static String requireValue(String value) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.DATA_SCOPE_FORBIDDEN, "数据范围缺少取值");
        }
        return value.trim();
    }

    public Type getType() {
        return type;
    }

    public String getValue() {
        return value;
    }

    public boolean isAll() {
        return type == Type.ALL;
    }

    public boolean isSelf() {
        return type == Type.SELF;
    }

    /** 回写为头部/日志形态。 */
    public String toScopeString() {
        return value == null ? type.name() : type.name() + ":" + value;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DataScope)) {
            return false;
        }
        DataScope other = (DataScope) o;
        return type == other.type && Objects.equals(value, other.value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, value);
    }

    @Override
    public String toString() {
        return toScopeString();
    }
}
