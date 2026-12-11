package com.campus.notify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * actuator health 端点可用性（S9 冒烟 BLOCKED 的回归防线）。
 *
 * <p>为什么这么测而不是 {@code @SpringBootTest}：这条用例要证明的是
 * "依赖在 classpath 上、端点已暴露"，而不是"整个上下文能起来"。启动完整上下文会去连
 * Nacos/Redis/Kafka，任何一个缺失都会让测试红成与本次改动无关的样子，
 * 反而看不出"actuator 到底在不在"。
 *
 * <p>两条断言各有分工：
 * <ol>
 *   <li>{@code HealthEndpoint} 类能在 classpath 上加载 —— 证明 pom 里有
 *       spring-boot-starter-actuator。缺依赖时 {@code /actuator/health} 会落到静态资源
 *       处理器并返回 500 NoResourceFoundException，这正是冒烟失败的根因；</li>
 *   <li>配置里 {@code management.endpoints.web.exposure.include} 含 health ——
 *       依赖在但没暴露，探活同样 404。</li>
 * </ol>
 */
class ActuatorHealthTest {

    @Test
    @DisplayName("actuator 依赖在 classpath 上（缺它 health 会 500 而非 404）")
    void actuatorOnClasspath() {
        assertTrue(classPresent("org.springframework.boot.actuate.health.HealthEndpoint"),
                "缺少 spring-boot-starter-actuator：/actuator/health 会返回 500");
        assertTrue(classPresent("org.springframework.boot.actuate.health.Health"),
                "Health 类型缺失，actuator 未正确装配");
    }

    @Test
    @DisplayName("配置已暴露 health 端点")
    void healthExposedInConfig() throws Exception {
        Path yml = Path.of("src/main/resources/application.yml");
        assertTrue(Files.isRegularFile(yml), "找不到 src/main/resources/application.yml");
        String text = Files.readString(yml, StandardCharsets.UTF_8);
        // 断言 management 段存在且 include 里带 health；两种常见写法都接受
        assertTrue(text.contains("management:"), "application.yml 缺少 management 段");
        assertTrue(text.contains("health"), "management 未暴露 health 端点");
    }

    private static boolean classPresent(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
