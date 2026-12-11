package com.campus.gateway.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.cloud.gateway.handler.predicate.PathRoutePredicateFactory;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关路由表回归测试（F-01）。
 *
 * <p>为什么必须读真实的 {@code application.yml} 而不用内存路由：F-01 的成因是"配置里写了什么"，
 * 不是"代码里判"什么。只测 {@code AuthRuleMatcher} 或手搓一份路由列表，配置被改坏时照样全绿——
 * 这正是 {@code /api/admin/**} 抢走画像权重接口后一直没被发现的原因（鉴权单测只关心"是不是 ADMIN"，
 * 谁也不关心"这条请求最终落到哪个服务"）。
 *
 * <p>路由匹配是<b>首个命中生效</b>，所以本测试按配置文件里的声明顺序逐条判定，
 * 与 {@code RoutePredicateHandlerMapping} 的语义一致。
 */
class GatewayAdminRouteTest {

    /** 配置里声明的路由，顺序即优先级。 */
    private static final List<RouteDefinition> ROUTES = loadRoutes();

    /**
     * 前端实际调用过的 /api/admin 路径 → 应该落到的服务。
     *
     * <p>取值来自 {@code frontend/src/api/index.js}，不是从契约表里抄的——契约只说"归谁"，
     * 真正会打到网关的是页面按钮。新增管理页接口时同步维护这张表，
     * 否则又会出现"契约上写着 A、路由发给 B"的静默 500。
     */
    private static Map<String, String> frontendAdminCalls() {
        Map<String, String> calls = new LinkedHashMap<>();
        // 用户管理（契约 §1.6/§1.7/§1.8）：账号、登录态、强制下线都在 auth-service
        calls.put("/api/admin/users", "auth-service");
        calls.put("/api/admin/users/10001/status", "auth-service");
        calls.put("/api/admin/users/10001/force-logout", "auth-service");
        // 角色权限配置（契约 §1.9）
        calls.put("/api/admin/roles/ADMIN/permissions", "auth-service");
        // 画像算法权重（契约 §2.9）：F-01 的受害接口，契约归 user-service
        calls.put("/api/admin/portrait/weights", "user-service");
        // 预警规则管理（契约 §5.7）
        calls.put("/api/admin/realtime/rules", "realtime-service");
        // 通知模板管理（契约 §7.7）
        calls.put("/api/admin/notify/templates", "notification-service");
        return calls;
    }

    @Test
    @DisplayName("F-01 画像权重接口路由到 user-service，而不是 auth-service")
    void portraitWeightsRoutesToUserService() {
        RouteDefinition hit = routeFor("/api/admin/portrait/weights");
        assertThat(hit).as("/api/admin/portrait/weights 必须命中某条路由").isNotNull();
        assertThat(hit.getId()).isEqualTo("user-service-portrait-admin");
        assertThat(hit.getUri()).hasToString("lb://user-service");
        // 反向断言：劫持它的是 auth-service 的粗规则 /api/admin/**，必须被前置的更具体规则挡在门外
        assertThat(hit.getId()).isNotEqualTo("auth-service");
    }

    @Test
    @DisplayName("/api/admin 下每条前端实际调用都落到契约指定的服务")
    void everyFrontendAdminCallHitsTheRightService() {
        Map<String, String> expected = frontendAdminCalls();
        assertThat(expected).as("管理端调用面覆盖四个服务").hasSize(7);

        List<String> mismatched = new ArrayList<>();
        expected.forEach((path, service) -> {
            RouteDefinition hit = routeFor(path);
            String actual = hit == null ? "<未匹配，网关直接 404>" : hit.getId();
            if (hit == null || !hit.getUri().toString().equals("lb://" + service)) {
                mismatched.add(path + " → " + actual + "（应为 lb://" + service + "）");
            }
        });
        assertThat(mismatched).as("被粗规则抢走的管理接口").isEmpty();
    }

    @Test
    @DisplayName("粗规则 /api/admin/** 仍保留给 auth-service，剩下的管理接口不受影响")
    void genericAdminRuleStillOwnedByAuthService() {
        // 契约 §0.4 里 /api/admin/** 属 auth-service；把三条更具体的规则插到它前面，
        // 不能顺带把它自己也挪走，否则账号管理页会转给别的服务。
        assertThat(routeFor("/api/admin/permissions").getId()).isEqualTo("auth-service");
        assertThat(routeFor("/api/admin/users/10001/status").getId()).isEqualTo("auth-service");
    }

    @Test
    @DisplayName("具体规则必须排在粗规则之前：顺序换了就等于没加")
    void specificAdminRoutesPrecedeGenericOne() {
        // 路由首个命中生效，这里直接断言声明顺序：若把 user-service-portrait-admin 挪到
        // auth-service 之后，F-01 会静默复发，而上面按路径断言的用例仍会红——顺序断言让原因更直白。
        assertThat(indexOf("user-service-portrait-admin")).isLessThan(indexOf("auth-service"));
        assertThat(indexOf("realtime-service-admin")).isLessThan(indexOf("auth-service"));
        assertThat(indexOf("notification-service-admin")).isLessThan(indexOf("auth-service"));
    }

    @Test
    @DisplayName("新增管理路由不越权：路由 id 唯一，且未改动既有服务路由")
    void routeTableStaysConsistent() {
        List<String> ids = ROUTES.stream().map(RouteDefinition::getId).toList();
        assertThat(ids).doesNotHaveDuplicates().contains("auth-service", "user-service", "graph-service",
                "data-service", "realtime-service", "ai-service", "notification-service",
                "file-service", "analytics-service");

        // 回归：非管理路径不受影响（这些路径此前从未出过问题，插入新路由不该改变它们的归属）
        assertThat(routeFor("/api/users/me").getId()).isEqualTo("user-service");
        assertThat(routeFor("/api/auth/login").getId()).isEqualTo("auth-service");
        assertThat(routeFor("/api/realtime/warnings").getId()).isEqualTo("realtime-service");
        assertThat(routeFor("/api/notify/templates").getId()).isEqualTo("notification-service");
    }

    // ---------- 路由表加载与匹配 ----------

    private static int indexOf(String routeId) {
        for (int i = 0; i < ROUTES.size(); i++) {
            if (ROUTES.get(i).getId().equals(routeId)) {
                return i;
            }
        }
        return -1;
    }

    /** 按声明顺序返回首个命中的路由；没有命中时返回 null。 */
    private static RouteDefinition routeFor(String path) {
        ServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path));
        for (RouteDefinition route : ROUTES) {
            boolean hit = route.getPredicates().stream()
                    .anyMatch(predicate -> "Path".equals(predicate.getName()) && matches(predicate, exchange));
            if (hit) {
                return route;
            }
        }
        return null;
    }

    /**
     * 用网关自己的 {@link PathRoutePredicateFactory} 判定，而不是自己写 startsWith 比较：
     * 手写的匹配规则和框架的语义一旦分叉，测试就成了"验证我的假设"。
     */
    private static boolean matches(org.springframework.cloud.gateway.handler.predicate.PredicateDefinition definition,
                                   ServerWebExchange exchange) {
        PathRoutePredicateFactory factory = new PathRoutePredicateFactory();
        PathRoutePredicateFactory.Config config = factory.newConfig();
        // YAML 里的 Path=/a/**,/b/** 会被绑成 arg 0 = "/a/**,/b/**"，由框架自己按逗号拆开，
        // 这里原样交给工厂，避免测试另写一套拆分逻辑
        config.setPatterns(new ArrayList<>(definition.getArgs().values()));
        Predicate<ServerWebExchange> predicate = factory.apply(config);
        return predicate.test(exchange);
    }

    private static List<RouteDefinition> loadRoutes() {
        Resource resource = new ClassPathResource("application.yml");
        try {
            List<PropertySource<?>> sources = new YamlPropertySourceLoader().load("gateway-application", resource);
            Binder binder = new Binder(ConfigurationPropertySources.from(sources));
            List<RouteDefinition> routes = binder
                    .bind("spring.cloud.gateway.routes", Bindable.listOf(RouteDefinition.class))
                    .orElse(List.of());
            assertThat(routes).as("application.yml 里必须声明网关路由").isNotEmpty();
            return routes;
        } catch (IOException e) {
            throw new UncheckedIOException("读取 application.yml 失败", e);
        }
    }
}
