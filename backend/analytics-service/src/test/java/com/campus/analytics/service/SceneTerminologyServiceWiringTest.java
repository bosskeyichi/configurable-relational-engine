package com.campus.analytics.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.lang.reflect.Constructor;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 构造器注入的装配契约（第十七轮 t72）。
 *
 * <h3>为什么需要这个测试</h3>
 * t72 的真实故障是 analytics-service <b>起不来</b>：{@code SceneTerminologyService} 有两个
 * 构造器而没有一个标 {@code @Autowired}，Spring 去找无参构造器，报
 * {@code No default constructor found}。
 *
 * <p><b>既有的单测一个都没红</b>——因为它们都走那个「供测试注入」的单参构造器，
 * 根本不经过 Spring 的构造器选择逻辑。这类缺陷单测天然看不见。
 *
 * <p>本测试不启动容器（那需要 5 秒且依赖数据库），只做一件单测能做的事：
 * 断言「多构造器的类上，恰好有一个标了 {@code @Autowired}」。
 * 把「Spring 能不能选中」这件事变成一个可在毫秒级验证的断言。
 *
 * <h3>它不能证明什么</h3>
 * 它证明的是注解在，不证明容器真的起来了——后者由交付报告里的真实启动日志证明
 * （{@code Started AnalyticsApplication in 5.235 seconds}）。两者互补，不能互相替代。
 */
class SceneTerminologyServiceWiringTest {

    @Test
    @DisplayName("SceneTerminologyService 有多个构造器时，恰好一个标了 @Autowired")
    void productionConstructorIsAutowired() {
        Constructor<?>[] ctors = SceneTerminologyService.class.getDeclaredConstructors();

        assertThat(ctors.length)
                .as("本测试的前提是「有多个构造器」；若只剩一个，Spring 4.3+ 会自动注入，"
                        + "这条断言就不再是防线，需要重新审视")
                .isGreaterThan(1);

        long annotated = Arrays.stream(ctors)
                .filter(c -> c.isAnnotationPresent(Autowired.class)
                        || Arrays.stream(c.getAnnotations())
                        .anyMatch(a -> a.annotationType().getName().endsWith(".Autowired")))
                .count();

        assertThat(annotated)
                .as("多构造器时必须恰好标一个 @Autowired——一个都不标 Spring 会找无参构造器并报 "
                        + "No default constructor found（t72 的真实故障）；标多个则 Spring 无法决定用哪个")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("被标注的是生产构造器（双参 AnalyticsProperties + ObjectMapper）")
    void annotatedOneIsTheProductionConstructor() {
        Constructor<?> target = Arrays.stream(SceneTerminologyService.class.getDeclaredConstructors())
                .filter(c -> c.getParameterCount() == 2)
                .findFirst()
                .orElseThrow(() -> new AssertionError("找不到双参构造器"));

        boolean annotated = target.isAnnotationPresent(Autowired.class)
                || Arrays.stream(target.getAnnotations())
                .anyMatch(a -> a.annotationType().getName().endsWith(".Autowired"));

        assertThat(annotated)
                .as("必须标生产构造器而不是测试构造器：标错的话容器会去注入测试用的 "
                        + "SceneConfigFetcher，而那个 Bean 在生产上下文里不存在，启动仍会失败")
                .isTrue();
    }
}
