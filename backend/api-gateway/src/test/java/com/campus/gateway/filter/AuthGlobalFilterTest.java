package com.campus.gateway.filter;

import com.campus.common.api.ErrorCode;
import com.campus.common.auth.DataScope;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.jwt.JwtTokenProvider;
import com.campus.gateway.config.AuthRuleMatcher;
import com.campus.gateway.config.AuthRulesProperties;
import com.campus.gateway.security.TokenBlacklistService;
import com.campus.gateway.support.GatewayErrorWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.impl.DefaultClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 网关全局鉴权过滤器：管理端口"内部令牌或 ADMIN"双通道（S-01～S-06）。
 *
 * <p>为什么这一层必须单独测：{@link AuthRuleMatcher} 的用例只证明"匹配到了哪条规则"，
 * 证明不了"匹配到之后确实按双通道放行/拦截"。中间隔着一个过滤器，
 * 分支写错（例如把内部令牌判断放到 JWT 之后）时规则测试全绿，线上却是 401 而非 30003。
 */
class AuthGlobalFilterTest {

    private static final String ADMIN_PATH = "/api/graph/admin/backfill-observed-at";
    private static final String TOKEN = "test-internal-token";

    private JwtTokenProvider jwtTokenProvider;
    private TokenBlacklistService blacklistService;
    private AuthGlobalFilter filter;

    @BeforeEach
    void setUp() {
        AuthRulesProperties properties = new AuthRulesProperties();
        properties.setInternalToken(TOKEN);

        jwtTokenProvider = mock(JwtTokenProvider.class);
        blacklistService = mock(TokenBlacklistService.class);
        // 黑名单默认不命中，省得每个用例都要 stub 一次
        when(blacklistService.isRevoked(anyString())).thenReturn(Mono.just(false));
        filter = new AuthGlobalFilter(jwtTokenProvider, new AuthRuleMatcher(properties),
                blacklistService, new GatewayErrorWriter(new ObjectMapper()));
    }

    // ---------- 通道一：内部令牌 ----------

    @Test
    @DisplayName("S-01 无令牌访问管理端口 → 30003，且不进控制器")
    void missingToken() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post(ADMIN_PATH));
        AtomicBoolean reached = new AtomicBoolean(false);

        filter.filter(exchange, chain(reached)).block();

        assertThat(reached).as("未带令牌的请求不得转发到下游").isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(body(exchange)).contains(String.valueOf(ErrorCode.INTERNAL_TOKEN_INVALID.getCode()));
    }

    @Test
    @DisplayName("S-02 错误令牌 → 30003")
    void wrongToken() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post(ADMIN_PATH).header("X-Internal-Token", "wrong-token"));
        AtomicBoolean reached = new AtomicBoolean(false);

        filter.filter(exchange, chain(reached)).block();

        assertThat(reached).isFalse();
        assertThat(body(exchange)).contains("30003");
    }

    @Test
    @DisplayName("S-03 正确内部令牌 → 放行，且不要求 JWT")
    void validInternalToken() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post(ADMIN_PATH).header("X-Internal-Token", TOKEN));
        AtomicBoolean reached = new AtomicBoolean(false);

        filter.filter(exchange, chain(reached)).block();

        assertThat(reached).as("带正确内部令牌应放行").isTrue();
        // 运维脚本没有 JWT，解析不能发生；否则这条通道等于要求先登录
        verify(jwtTokenProvider, never()).parse(any());
    }

    // ---------- 通道二：ADMIN 角色 ----------

    @Test
    @DisplayName("S-04 ADMIN 角色 JWT（无内部令牌）→ 放行")
    void adminJwtAllowed() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post(ADMIN_PATH).header("Authorization", "Bearer admin-jwt"));
        AtomicBoolean reached = new AtomicBoolean(false);
        stubPrincipal(List.of("ADMIN"));

        filter.filter(exchange, chain(reached)).block();

        assertThat(reached).as("ADMIN 角色应可访问管理端口（项目负责人确认的双通道之一）").isTrue();
    }

    @Test
    @DisplayName("S-04 普通登录用户（STUDENT）→ 30003，不是 401，也不是 30001")
    void normalUserRejected() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post(ADMIN_PATH).header("Authorization", "Bearer student-jwt"));
        AtomicBoolean reached = new AtomicBoolean(false);
        stubPrincipal(List.of("STUDENT"));

        filter.filter(exchange, chain(reached)).block();

        assertThat(reached).isFalse();
        String body = body(exchange);
        // 30001 会让调用方以为"换个角色再来"，但管理端口并不面向业务角色；
        // 20001 会让已登录用户以为没登录。两者都会带偏排查方向。
        assertThat(body).as("普通登录用户应看到 30003").contains("30003");
        assertThat(body).doesNotContain("20001").doesNotContain("30001");
    }

    @Test
    @DisplayName("S-04 多角色用户（STUDENT,ADMIN）→ 放行，不能因为第一个角色不是 ADMIN 就拒")
    void multiRoleUserWithAdminAllowed() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post(ADMIN_PATH).header("Authorization", "Bearer multi-jwt"));
        AtomicBoolean reached = new AtomicBoolean(false);
        stubPrincipal(List.of("STUDENT", "ADMIN"));

        filter.filter(exchange, chain(reached)).block();

        assertThat(reached).isTrue();
    }

    // ---------- 收紧不外溢 ----------

    @Test
    @DisplayName("S-05 相邻居普通图接口不受影响：无 JWT 仍是 401（收紧未外溢）")
    void normalGraphApiUnaffected() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/graph/graph"));
        AtomicBoolean reached = new AtomicBoolean(false);

        filter.filter(exchange, chain(reached)).block();

        assertThat(reached).isFalse();
        assertThat(body(exchange)).contains("20001");
    }

    @Test
    @DisplayName("S-06 管理端口四个写接口逐个拦：不只看一个（漏配一个就等于没收紧）")
    void allAdminEndpointsRejected() {
        String[] paths = {
                "/api/graph/admin/backfill-observed-at",
                "/api/graph/admin/demo",
                "/api/graph/admin/import",
                "/api/graph/admin/clear"
        };
        for (String path : paths) {
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post(path));
            AtomicBoolean reached = new AtomicBoolean(false);
            filter.filter(exchange, chain(reached)).block();
            assertThat(reached).as("%s 未带令牌仍被转发", path).isFalse();
            assertThat(body(exchange)).as("%s 应返回 30003", path).contains("30003");
        }
    }

    // ---------- A-03 学号头 ----------

    @Test
    @DisplayName("A-03 已绑定学号：注入 X-User-Student-Id，且客户端伪造的同名头被覆盖")
    void studentIdHeaderInjectedAndOverwritten() {
        stubPrincipalWithStudent(20210001L);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/users/me")
                        .header("Authorization", "Bearer token")
                        .header("X-User-Student-Id", "99999999"));

        filter.filter(exchange, chain(new AtomicBoolean())).block();

        ServerHttpRequest forwarded = exchange.getRequest();
        assertThat(forwarded.getHeaders().getFirst("X-User-Student-Id"))
                .as("客户端自带的学号必须被网关覆盖，否则等于绕过未绑定校验")
                .isEqualTo("20210001");
    }

    @Test
    @DisplayName("A-03 未绑定学号：不注入该头，客户端伪造的也要剥掉")
    void studentIdHeaderStrippedWhenUnbound() {
        stubPrincipalWithStudent(null);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/users/me")
                        .header("Authorization", "Bearer token")
                        .header("X-User-Student-Id", "20210001"));

        filter.filter(exchange, chain(new AtomicBoolean())).block();

        assertThat(exchange.getRequest().getHeaders().getFirst("X-User-Student-Id"))
                .as("未绑定学号的账号不得携带任何学号头")
                .isNull();
    }

    /** 让 JWT 解析返回一个带指定学号的主体；studentId 传 null 表示未绑定。 */
    private void stubPrincipalWithStudent(Long studentId) {
        Claims claims = new DefaultClaims(Map.of(
                JwtTokenProvider.CLAIM_TYPE, JwtTokenProvider.TYPE_ACCESS,
                "jti", "jti-test",
                "sub", "1"));
        when(jwtTokenProvider.parse(anyString())).thenReturn(claims);
        when(jwtTokenProvider.toPrincipal(any(Claims.class)))
                .thenReturn(new UserPrincipal(1L, "zhangsan", studentId, "张三",
                        List.of("STUDENT"), List.of(), DataScope.SELF));
    }

    /** 让 JWT 解析返回一个带指定角色的主体，模拟"已登录用户"。 */
    private void stubPrincipal(List<String> roles) {
        Claims claims = new DefaultClaims(Map.of(
                JwtTokenProvider.CLAIM_TYPE, JwtTokenProvider.TYPE_ACCESS,
                "jti", "jti-test",
                "sub", "1"));
        when(jwtTokenProvider.parse(anyString())).thenReturn(claims);
        when(jwtTokenProvider.toPrincipal(any(Claims.class)))
                .thenReturn(new UserPrincipal(1L, "20210001", "测试用户", roles, DataScope.SELF));
    }

    private static GatewayFilterChain chain(AtomicBoolean flag) {
        return exchange -> {
            flag.set(true);
            return Mono.empty();
        };
    }

    private static String body(MockServerWebExchange exchange) {
        return exchange.getResponse().getBodyAsString().block();
    }

    private static String body(ServerWebExchange exchange) {
        return ((MockServerWebExchange) exchange).getResponse().getBodyAsString().block();
    }
}
