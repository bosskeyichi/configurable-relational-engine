package com.campus.gateway.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 跨域过滤器是否真的会写 CORS 头（第十六轮 t55）。
 *
 * <h3>为什么这个测试针对的是 {@link CorsWebFilter} 本身</h3>
 * t49 实测的缺陷是：{@code CorsOriginPolicy} 的单测全绿，但网关对白名单内的来源
 * 照样返回 403 且没有 {@code Access-Control-Allow-Origin}——因为当时实现的是
 * {@code WebFluxConfigurer.addCorsMappings}，而网关路由走
 * {@code RoutePredicateHandlerMapping}，那个 mapping 上的 CORS 注册对它完全不可见。
 *
 * <p><b>策略正确 ≠ 生效。</b>所以本测试断言的是「过滤器处理一个请求后，
 * 响应头里到底有没有 Access-Control-Allow-Origin」，而不是策略对象的判定结果。
 *
 * <h3>为什么不用 @SpringBootTest 起真实端口</h3>
 * 试过：Reactor Netty 在测试环境里 {@code request.getURI().getScheme()} 为 null，
 * {@code CorsUtils.isSameOrigin} 直接抛 {@code Actual request scheme must not be null}
 * 变成 500——那是测试宿主的限制，不是过滤器的问题（真实网关实例的 curl 证据
 * 见交付报告，那里 scheme 正常、响应头齐全）。
 *
 * <p>用 {@link MockServerHttpRequest} 显式带上 scheme，就能在没有宿主限制的前提下
 * 验到过滤器的真实行为。
 */
class CorsWebFilterTest {

    private static CorsWebFilter filterFor(String allowedOrigins) {
        return new CorsConfig(allowedOrigins).corsWebFilter();
    }

    /** 跑一次过滤器，返回响应头。下游用 200 占位，只为让过滤器把响应头写完。 */
    private static HttpHeaders run(CorsWebFilter filter, MockServerWebExchange exchange) {
        exchange.getResponse().setStatusCode(HttpStatus.OK);
        filter.filter(exchange, ex -> Mono.empty()).block();
        return exchange.getResponse().getHeaders();
    }

    @Test
    @DisplayName("白名单内来源的预检拿到 Access-Control-Allow-Origin（t49 缺的正是这个头）")
    void allowedOriginGetsHeader() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.options("http://127.0.0.1:18081/api/auth/login")
                        .header(HttpHeaders.ORIGIN, "http://127.0.0.1:5173")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .build());

        HttpHeaders headers = run(filterFor("http://127.0.0.1:5173"), exchange);

        assertThat(headers.getAccessControlAllowOrigin()).isEqualTo("http://127.0.0.1:5173");
        assertThat(headers.getAccessControlAllowCredentials()).isTrue();
        assertThat(headers.getAccessControlExposeHeaders()).contains("X-Trace-Id");
    }

    @Test
    @DisplayName("第二个白名单来源同样放行（多设备访问的前提）")
    void secondAllowedOriginGetsHeader() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.options("http://10.250.0.229:18081/api/auth/login")
                        .header(HttpHeaders.ORIGIN, "http://10.250.0.229:5173")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .build());

        HttpHeaders headers = run(filterFor("http://127.0.0.1:5173,http://10.250.0.229:5173"), exchange);

        assertThat(headers.getAccessControlAllowOrigin()).isEqualTo("http://10.250.0.229:5173");
    }

    @Test
    @DisplayName("白名单外来源被拒，且不回显它的 Origin")
    void disallowedOriginRejected() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.options("http://127.0.0.1:18081/api/auth/login")
                        .header(HttpHeaders.ORIGIN, "http://evil.example.com")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .build());

        HttpHeaders headers = run(filterFor("http://127.0.0.1:5173"), exchange);

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(headers.getAccessControlAllowOrigin()).isNull();
    }

    @Test
    @DisplayName("实际请求（非预检）也带 CORS 头——/actuator/** 这类不经路由的端点同样覆盖")
    void actualRequestAlsoGetsHeader() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("http://127.0.0.1:18081/actuator/health")
                        .header(HttpHeaders.ORIGIN, "http://127.0.0.1:5173")
                        .build());

        HttpHeaders headers = run(filterFor("http://127.0.0.1:5173"), exchange);

        // 这条是「为什么选 CorsWebFilter 而不是 globalcors」的判据：
        // globalcors 只作用于网关 FilteringWebHandler，对 /actuator/** 无效。
        assertThat(headers.getAccessControlAllowOrigin()).isEqualTo("http://127.0.0.1:5173");
    }

    @Test
    @DisplayName("不带 Origin 的请求不受影响（同源/服务端调用）")
    void requestWithoutOriginUnaffected() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("http://127.0.0.1:18081/actuator/health").build());

        HttpHeaders headers = run(filterFor("http://127.0.0.1:5173"), exchange);

        assertThat(headers.getAccessControlAllowOrigin()).isNull();
    }

    /**
     * t4 修的反向陷阱：空清单不能被 Spring 内部填成 {@code "*"}。
     *
     * <p>策略对象已保证空配置回落到本机开发端口；本断言补的是「过滤器构造时
     * 不会把空数组交给 Spring」这一步——{@code allowedOriginPatterns(new String[0])}
     * 会被 {@code ObjectUtils.isEmpty} 判定为空并填成通配，等于全放。
     */
    @Test
    @DisplayName("空配置不变成通配：仍只放本机开发端口，外部来源被拒")
    void emptyConfigDoesNotBecomeWildcard() {
        CorsConfig config = new CorsConfig("");
        assertThat(config.getOriginPolicy().allowsAnyOrigin()).isFalse();

        CorsWebFilter filter = config.corsWebFilter();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.options("http://127.0.0.1:18081/api/auth/login")
                        .header(HttpHeaders.ORIGIN, "http://evil.example.com")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .build());

        HttpHeaders headers = run(filter, exchange);

        assertThat(headers.getAccessControlAllowOrigin())
                .as("空配置若被填成通配，这里会回显 evil.example.com——那等于全放")
                .isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
