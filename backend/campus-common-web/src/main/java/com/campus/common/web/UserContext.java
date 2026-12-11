package com.campus.common.web;

import com.campus.common.api.ErrorCode;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.exception.BizException;

/**
 * 当前请求用户上下文（由 {@link IdentityHeaderFilter} 从网关头部还原）。
 */
public final class UserContext {

    private static final ThreadLocal<UserPrincipal> HOLDER = new ThreadLocal<>();

    private UserContext() {
    }

    public static void set(UserPrincipal principal) {
        HOLDER.set(principal);
    }

    public static UserPrincipal get() {
        return HOLDER.get();
    }

    /** 必须已登录，否则 401/20001。 */
    public static UserPrincipal require() {
        UserPrincipal principal = HOLDER.get();
        if (principal == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return principal;
    }

    public static void clear() {
        HOLDER.remove();
    }
}
