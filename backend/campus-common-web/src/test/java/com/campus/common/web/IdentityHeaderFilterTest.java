package com.campus.common.web;

import com.campus.common.auth.DataScope;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.constant.HeaderNames;
import com.campus.common.context.TraceContext;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关头 → 身份还原（契约 §0.4）：学号只认 {@code X-User-Student-Id}，不回退 account。
 *
 * <p>为什么单独测这一层：{@code StudentSelfIdResolver} 只消费 {@code principal.getStudentId()}，
 * 而那个值是在这里从请求头解析出来的。头解析写错（例如把 account 当学号兜底）时
 * resolver 的单测全绿，线上仍然按账号猜学号——那正是 A-03 的形态。
 */
class IdentityHeaderFilterTest {

    private final IdentityHeaderFilter filter = new IdentityHeaderFilter();

    @AfterEach
    void clear() {
        UserContext.clear();
        TraceContext.clear();
    }

    /** 跑一次过滤器，返回请求结束后观察到的身份（filter 在 finally 里清空上下文，故在链内取）。 */
    private UserPrincipal principalOf(MockHttpServletRequest request) throws Exception {
        AtomicReference<UserPrincipal> seen = new AtomicReference<>();
        FilterChain chain = (req, resp) -> seen.set(UserContext.get());
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        return seen.get();
    }

    private static MockHttpServletRequest request(String userId, String account, String studentIdHeader) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HeaderNames.USER_ID, userId);
        request.addHeader(HeaderNames.USER_ACCOUNT, account);
        request.addHeader(HeaderNames.USER_NAME, "测试用户");
        request.addHeader(HeaderNames.USER_ROLES, "STUDENT");
        request.addHeader(HeaderNames.USER_SCOPE, "SELF");
        if (studentIdHeader != null) {
            request.addHeader(HeaderNames.USER_STUDENT_ID, studentIdHeader);
        }
        return request;
    }

    @Test
    @DisplayName("学生态·已绑定：头里的学号原样进主体，与 account 无关")
    void studentIdFromHeader() throws Exception {
        UserPrincipal p = principalOf(request("7", "zhangsan", "20210001"));

        assertThat(p.getUserId()).isEqualTo(7L);
        assertThat(p.getAccount()).isEqualTo("zhangsan");
        assertThat(p.getStudentId()).isEqualTo(20210001L);
    }

    @Test
    @DisplayName("学生态·未绑定：account 是全数字也不当学号，studentId 为 null")
    void noFallbackToAccount() throws Exception {
        UserPrincipal p = principalOf(request("7", "20210009", null));

        assertThat(p.getStudentId()).as("回退到 account 就是 A-03 本身").isNull();
    }

    @Test
    @DisplayName("教师/管理员态：无学号头，主体 studentId 为 null，数据范围仍按角色解析")
    void nonStudentHasNoStudentId() throws Exception {
        MockHttpServletRequest teacher = request("8", "10001", null);
        teacher.removeHeader(HeaderNames.USER_ROLES);
        teacher.addHeader(HeaderNames.USER_ROLES, "TEACHER");
        teacher.removeHeader(HeaderNames.USER_SCOPE);
        teacher.addHeader(HeaderNames.USER_SCOPE, "COLLEGE:1");

        UserPrincipal p = principalOf(teacher);

        assertThat(p.getStudentId()).isNull();
        assertThat(p.getScope().getType()).isEqualTo(DataScope.Type.COLLEGE);
        assertThat(p.hasRole("TEACHER")).isTrue();
    }

    @Test
    @DisplayName("学号头格式非法：按未绑定处理，不抛异常（否则 500 而不是 40002）")
    void malformedStudentIdHeader() throws Exception {
        UserPrincipal p = principalOf(request("7", "zhangsan", "abc"));

        assertThat(p.getStudentId()).isNull();
    }
}
