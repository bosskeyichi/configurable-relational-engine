package com.campus.user.config;

import com.campus.common.api.ErrorCode;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.exception.BizException;
import com.campus.common.web.SelfIdResolver;
import org.springframework.stereotype.Component;

/**
 * 学生业务主键解析：只认账号表里显式登记的学号（登录时写进 JWT、网关透传）。
 *
 * <p>旧实现按「学生登录名=学号」把纯数字 account 直接当学号，看似能跑通，实际是把
 * 巧合当契约（A-03）：注册时 account 恰好填了 20210001 才有画像，换 test01 立刻查不到，
 * 前端再静默降级到 mock。这里的约束是——没有登记映射就不猜，明确按 40002 报出去。
 *
 * <p>为什么抛 40002 而不是返回 0 或 userId：调用方（画像/资料/同学推荐）拿到任何
 * 一个数字都会去查库，查不到就变成「学生不存在」的 40002；返回 userId 更糟，
 * 会把 auth 自增 id 当学号拼进 SQL，命中的是另一个学生的数据。前端已有 40002 分支
 * 显示「当前账号没有学生档案」，是正常状态而不是故障。
 */
@Component
public class StudentSelfIdResolver implements SelfIdResolver {

    @Override
    public long resolve(UserPrincipal principal) {
        Long studentId = principal.getStudentId();
        if (studentId == null) {
            // 教师/辅导员/管理员，以及未绑定学号的学生账号都走这里
            throw new BizException(ErrorCode.STUDENT_NOT_FOUND);
        }
        return studentId;
    }
}
