package com.campus.data;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * profile 分层的 Nacos 隔离（§103 任务4 的回归防线）。
 *
 * <p>要防的是什么：{@code spring.config.import} 在 ConfigData 阶段由
 * NacosConfigDataLocationResolver / NacosConfigDataLoader 处理，这两个类注册在 spring.factories，
 * 不属于 auto-configuration，所以 spring.autoconfigure.exclude 对它们无效。
 * 只要主配置里留着 optional:nacos:...，任何 profile 启动都会建 gRPC 客户端，
 * 对 9848 每 5s 重试一次 Connection refused。optional 只表示"连不上不报错"，不表示"不去连"。
 *
 * <p>实测证据（2026-11-30）：
 * <ul>
 *   <li>把 import 留在主配置、只加 exclude → h2selfcheck 启动仍有 42 次 9848 重试</li>
 *   <li>把 import 移到 application-full.yml → h2selfcheck 启动 9848=0 / nacos=0 / ERROR=0</li>
 *   <li>同一 jar 用 --spring.profiles.active=full 启动 → 9848=32 / NacosConfigDataLoader 出现，证明 full 档没被削掉</li>
 * </ul>
 */
class NacosProfileIsolationTest {

    private StandardEnvironment load(String profile) throws IOException {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<PropertySource<?>> sources =
                loader.load(profile, new ClassPathResource("application-" + profile + ".yml"));
        assertFalse(sources.isEmpty(), "application-" + profile + ".yml 不存在或解析为空");
        StandardEnvironment env = new StandardEnvironment();
        sources.forEach(env.getPropertySources()::addFirst);
        return env;
    }

    private List<String> excludes(StandardEnvironment env) {
        return Binder.get(env)
                .bind("spring.autoconfigure.exclude", Bindable.listOf(String.class))
                .orElse(List.of());
    }

    /**
     * spring.config.import 是 ConfigData 专用键：Spring Boot 在 ConfigData 阶段把它消费掉，
     * 之后既不在 Environment 属性里，Binder 也绑不到（实测两种读法都拿到空值，不代表配置没写）。
     * 所以直接读 YAML 的原始 Map 逐层导航 —— 这也是对"文件里到底写了什么"最直接的判据。
     */
    /**
     * spring.config.import 是 ConfigData 专用键：Spring Boot 在 ConfigData 阶段消费后把它从
     * Environment 里剔除，YamlPropertySourceLoader 与 Binder 都读不到（实测均为空，
     * 不代表文件里没写）。所以这里直接读文件原文判断 —— 对"这份 profile 文件到底有没有
     * 声明远程配置导入"来说，原文是唯一不被框架语义掩盖的证据。
     */
    private String rawOf(String profile) throws IOException {
        // 空串表示主配置 application.yml：拼成 application-.yml 会找不到资源
        String name = profile.isEmpty() ? "application.yml" : "application-" + profile + ".yml";
        ClassPathResource res = new ClassPathResource(name);
        try (java.io.InputStream in = res.getInputStream()) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private boolean declaresNacosImport(String raw) {
        for (String line : raw.split("\\R")) {
            String t = line.trim();
            if (t.startsWith("#")) continue;   // 注释里的示例不算声明
            if (t.contains("nacos:") && (t.startsWith("- optional:") || t.startsWith("- nacos:"))) return true;
        }
        return false;
    }

    private boolean declaresNacosServerAddr(String raw) {
        for (String line : raw.split("\\R")) {
            String t = line.trim();
            if (t.startsWith("#")) continue;
            if (t.startsWith("server-addr:")) return true;
        }
        return false;
    }

    @Test
    @DisplayName("主配置里没有 Nacos import：否则任何 profile 都会去连 9848")
    void mainConfigHasNoNacosImport() throws IOException {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<PropertySource<?>> sources = loader.load("main", new ClassPathResource("application.yml"));
        StandardEnvironment env = new StandardEnvironment();
        sources.forEach(env.getPropertySources()::addFirst);
        String raw = rawOf("");
        assertFalse(declaresNacosImport(raw),
                "application.yml 不能声明 nacos import：它在 ConfigData 阶段就建 Nacos gRPC 客户端，"
                        + "autoconfigure.exclude 拦不住，只有 profile 专属文件才能做到按档隔离");
        assertNull(env.getProperty("spring.cloud.nacos.server-addr"),
                "application.yml 不能配 spring.cloud.nacos：这是 full 档专属内容");
    }

    @Test
    @DisplayName("h2selfcheck 档排除 Nacos 自动配置且不导入远程配置")
    void h2selfcheckIsolatesNacos() throws IOException {
        StandardEnvironment env = load("h2selfcheck");
        assertFalse(declaresNacosImport(rawOf("h2selfcheck")),
                "自检档不能声明 nacos import：任何一次声明都会让 ConfigData 阶段去连 9848");
        List<String> ex = excludes(env);
        assertTrue(ex.contains("com.alibaba.cloud.nacos.NacosConfigAutoConfiguration"),
                "缺少 NacosConfigAutoConfiguration 排除项（远程配置仍会连 9848）");
        assertTrue(ex.contains("com.alibaba.cloud.nacos.NacosServiceAutoConfiguration"),
                "缺少 NacosServiceAutoConfiguration 排除项（gRPC 客户端仍会重连）");
        assertTrue(ex.stream().anyMatch(e -> e.endsWith("NacosServiceRegistryAutoConfiguration")),
                "缺少 NacosServiceRegistryAutoConfiguration 排除项（服务仍会尝试注册）");
    }

    @Test
    @DisplayName("full 档保留 Nacos import 与服务发现地址")
    void fullKeepsNacos() throws IOException {
        StandardEnvironment env = load("full");
        String raw = rawOf("full");
        assertTrue(declaresNacosImport(raw),
                "full 档必须保留 nacos import，否则 Nacos 集中配置失效");
        assertTrue(declaresNacosServerAddr(raw),
                "full 档必须保留 server-addr，否则注册与配置都没有目标地址");
        String addr = env.getProperty("spring.cloud.nacos.server-addr");
        assertTrue(addr != null && !addr.isBlank(),
                "full 档必须保留 spring.cloud.nacos.server-addr");
        assertTrue(excludes(env).isEmpty(),
                "full 档不能排除 Nacos 自动配置：排除后注册与配置都不工作");
    }
}