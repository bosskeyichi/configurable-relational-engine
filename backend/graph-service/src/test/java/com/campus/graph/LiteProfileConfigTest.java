package com.campus.graph;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * lite 档配置（第十一轮 G-01 回归防线）。
 *
 * <p>修复前的状况：默认 application.yml 的 datasource 指向 MySQL、{@code graph.store} 缺省走 Neo4j，
 * 本机两样都没有，启动后 health 直接 503，日志刷 Connection refused 7687。
 * 当时能起全靠手工拼 5 个启动参数，漏一个就起不来。
 *
 * <p>这条用例把 application-lite.yml 真正解析成 PropertySource 再断言关键覆盖项，
 * 而不是 grep 文本：YAML 缩进写错、键名拼错（例如 {@code graph.store} 写成 {@code graph.store.mode}）
 * 时文本断言仍会绿，解析断言会红。
 */
class LiteProfileConfigTest {

    private Map<String, Object> loadLiteYaml() throws IOException {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<org.springframework.core.env.PropertySource<?>> sources =
                loader.load("lite", new ClassPathResource("application-lite.yml"));
        assertTrue(!sources.isEmpty(), "application-lite.yml 不存在或解析为空");
        PropertySource<?> ps = sources.get(0);
        Map<String, Object> flat = new LinkedHashMap<>();
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(ps);
        Binder binder = Binder.get(env);
        // 用 Binder 逐个取关键键，顺便证明这些键在 YAML 里确实可寻址
        for (String key : KEYS) {
            Object v = binder.bind(key, Object.class).orElse(null);
            if (v != null) {
                flat.put(key, v);
            }
        }
        return flat;
    }

    private static final String[] KEYS = {
            "spring.datasource.url",
            "spring.datasource.driver-class-name",
            "spring.sql.init.mode",
            "spring.sql.init.schema-locations",
            "graph.store",
            "graph.sync.enabled",
            "graph.algo.engine",
            "graph.engine.scene",
            "management.endpoints.web.exposure.include"
    };

    @Test
    @DisplayName("lite 档用 H2 内存库，不连 MySQL")
    void liteUsesH2() throws IOException {
        Map<String, Object> cfg = loadLiteYaml();
        String url = String.valueOf(cfg.get("spring.datasource.url"));
        assertTrue(url.startsWith("jdbc:h2:mem:"), "lite 档 datasource 必须是 H2 内存库，实际：" + url);
        assertTrue(url.contains("MODE=MySQL"), "H2 需保持 MySQL 方言，避免 SQL 分叉");
        assertEquals("org.h2.Driver", cfg.get("spring.datasource.driver-class-name"));
    }

    @Test
    @DisplayName("lite 档自动建表：schema-graph.sql 必须执行，否则审计查询全 500")
    void liteInitializesSchema() throws IOException {
        Map<String, Object> cfg = loadLiteYaml();
        assertEquals("always", cfg.get("spring.sql.init.mode"));
        assertEquals("classpath:schema-graph.sql", cfg.get("spring.sql.init.schema-locations"));
    }

    @Test
    @DisplayName("lite 档用内存图存储，不连 Neo4j")
    void liteUsesMemoryStore() throws IOException {
        Map<String, Object> cfg = loadLiteYaml();
        assertEquals("memory", cfg.get("graph.store"), "lite 档必须覆盖 graph.store=memory，否则缺省走 Neo4j");
        assertEquals("local", cfg.get("graph.algo.engine"));
    }

    @Test
    @DisplayName("lite 档关闭 Kafka 同步与定时任务，避免无依赖环境启动时反复重连")
    void liteDisablesExternalListeners() throws IOException {
        Map<String, Object> cfg = loadLiteYaml();
        assertEquals(Boolean.FALSE, cfg.get("graph.sync.enabled"));
    }

    @Test
    @DisplayName("lite 档暴露 health 端点")
    void liteExposesHealth() throws IOException {
        Map<String, Object> cfg = loadLiteYaml();
        assertNotNull(cfg.get("management.endpoints.web.exposure.include"));
        assertTrue(String.valueOf(cfg.get("management.endpoints.web.exposure.include")).contains("health"));
    }

    @Test
    @DisplayName("lite 档排除 Neo4j 自动配置：memory 档不该被 7687 的 health 探针拖成 503")
    void liteExcludesNeo4jAutoConfiguration() throws IOException {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        java.util.List<org.springframework.core.env.PropertySource<?>> sources =
                loader.load("lite", new ClassPathResource("application-lite.yml"));
        org.springframework.core.env.StandardEnvironment env = new org.springframework.core.env.StandardEnvironment();
        sources.forEach(env.getPropertySources()::addFirst);
        // YAML 里是列表，env.getProperty 取不到，必须用 Binder 按列表绑定
        List<String> excludes = Binder.get(env)
                .bind("spring.autoconfigure.exclude",
                        org.springframework.boot.context.properties.bind.Bindable.listOf(String.class))
                .orElse(List.of());
        assertFalse(excludes.isEmpty(), "lite 档必须排除 Neo4j 自动配置，否则 health 会去连 7687 并判 DOWN");
        assertTrue(excludes.contains("org.springframework.boot.autoconfigure.neo4j.Neo4jAutoConfiguration"),
                "缺少 Neo4jAutoConfiguration 排除项");
        assertTrue(excludes.stream().anyMatch(e -> e.contains("Neo4jDataAutoConfiguration")),
                "缺少 Neo4jDataAutoConfiguration 排除项");
    }

    @Test
    @DisplayName("lite 档完全不加载 Nacos 自动配置：9848 的 Connection refused 不该再出现")
    void liteExcludesNacosAutoConfiguration() throws IOException {
        List<String> excludes = loadExcludes();
        // 只关 enabled=false 时，NacosServiceAutoConfiguration 仍会建 gRPC 客户端，
        // remote.worker 每 5s 重试 9848 并在日志里刷 ERROR。必须把类本身排除掉。
        assertTrue(excludes.contains("com.alibaba.cloud.nacos.NacosConfigAutoConfiguration"),
                "缺少 NacosConfigAutoConfiguration 排除项（远程配置会继续连 9848）");
        assertTrue(excludes.contains("com.alibaba.cloud.nacos.NacosServiceAutoConfiguration"),
                "缺少 NacosServiceAutoConfiguration 排除项（gRPC 客户端仍会重连）");
        assertTrue(excludes.stream().anyMatch(e -> e.endsWith("NacosDiscoveryAutoConfiguration")),
                "缺少 NacosDiscoveryAutoConfiguration 排除项");
        assertTrue(excludes.stream().anyMatch(e -> e.endsWith("NacosServiceRegistryAutoConfiguration")),
                "缺少 NacosServiceRegistryAutoConfiguration 排除项（服务仍会尝试注册）");
    }

    @Test
    @DisplayName("lite 档显式置空 config.import：optional 不等于不连接")
    void liteClearsConfigImport() throws IOException {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<org.springframework.core.env.PropertySource<?>> sources =
                loader.load("lite", new ClassPathResource("application-lite.yml"));
        org.springframework.core.env.StandardEnvironment env = new org.springframework.core.env.StandardEnvironment();
        sources.forEach(env.getPropertySources()::addFirst);
        // optional:nacos:... 的 optional 只表示"连不上不报错"，连接尝试本身照旧发生。
        // 空串才是"不加载"。这是本次隔离的关键判据，不能只看 enabled。
        assertEquals("", env.getProperty("spring.config.import"),
                "lite 档必须把 spring.config.import 显式置空，否则仍会尝试连 Nacos 拉配置");
    }

    private List<String> loadExcludes() throws IOException {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<org.springframework.core.env.PropertySource<?>> sources =
                loader.load("lite", new ClassPathResource("application-lite.yml"));
        org.springframework.core.env.StandardEnvironment env = new org.springframework.core.env.StandardEnvironment();
        sources.forEach(env.getPropertySources()::addFirst);
        return Binder.get(env)
                .bind("spring.autoconfigure.exclude",
                        org.springframework.boot.context.properties.bind.Bindable.listOf(String.class))
                .orElse(List.of());
    }

    @Test
    @DisplayName("lite 档默认场景是 campus（换默认场景等于换业务域）")
    void liteKeepsCampusScene() throws IOException {
        Map<String, Object> cfg = loadLiteYaml();
        assertEquals("campus", cfg.get("graph.engine.scene"));
    }
}
