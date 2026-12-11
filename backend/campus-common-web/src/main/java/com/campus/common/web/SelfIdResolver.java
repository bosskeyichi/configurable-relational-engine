package com.campus.common.web;

import com.campus.common.auth.UserPrincipal;

/**
 * 「当前用户自己的业务主键」解析器。
 *
 * <p>为什么需要：auth 的 {@code sys_user.id} 是自增主键，而学生业务主键是学号
 * （{@code student_info.student_id}）。JWT 的 sub 与网关注入的 {@code X-User-Id}
 * 都是自增 id，直接拿它当 student_id 查必定查不到。默认实现返回 userId（兼容
 * 主键即业务主键的服务）；user-service 覆盖为「只认账号表里登记的学号」。
 *
 * <p>实现约束：不得从 {@code account} 或 {@code userId} 推断学号。旧实现把纯数字
 * account 直接当学号，靠的是「注册时 account 恰好填了学号」这一巧合（A-03）；
 * 没有登记映射时必须让调用方拿到 40002，而不是一个看起来像学号的数字。
 */
public interface SelfIdResolver {

    /** 默认：自增主键即业务主键。 */
    SelfIdResolver DEFAULT = UserPrincipal::getUserId;

    long resolve(UserPrincipal principal);
}
