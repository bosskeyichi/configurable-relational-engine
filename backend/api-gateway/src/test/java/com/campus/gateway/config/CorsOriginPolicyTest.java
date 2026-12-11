package com.campus.gateway.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 跨域允许来源策略。
 *
 * <p>为什么必须单独测：这份策略是"允许任意站点带凭证访问"这条风险的唯一闸门，
 * 而它只在浏览器里生效，服务端单测看不出来。把判定逻辑抽出来后，
 * 至少"空配置不等于放开"这件事能被钉住。
 */
class CorsOriginPolicyTest {

    @Test
    @DisplayName("空配置回落到本机开发端口，不放行任意来源")
    void emptyConfigFallsBackToLocalOnly() {
        CorsOriginPolicy policy = CorsOriginPolicy.fromCommaSeparated("");

        assertThat(policy.allowsAnyOrigin()).as("空配置不得变成通配").isFalse();
        assertThat(policy.getPatterns()).containsExactlyElementsOf(CorsOriginPolicy.LOCAL_DEV_DEFAULTS);
        assertThat(policy.isAllowed("http://localhost:5173")).isTrue();
        assertThat(policy.isAllowed("https://evil.example.com")).isFalse();
    }

    @Test
    @DisplayName("逗号分隔的环境变量被解析成多条来源，前后空白被裁掉")
    void parsesCommaSeparated() {
        CorsOriginPolicy policy = CorsOriginPolicy.fromCommaSeparated(
                " https://a.example.com , https://b.example.com:8443 ");

        assertThat(policy.getPatterns()).containsExactly("https://a.example.com", "https://b.example.com:8443");
        assertThat(policy.isAllowed("https://a.example.com")).isTrue();
        assertThat(policy.isAllowed("https://b.example.com:8443")).isTrue();
        assertThat(policy.isAllowed("https://c.example.com")).isFalse();
    }

    @Test
    @DisplayName("支持 Ant 通配，覆盖局域网不同端口的同一台机器")
    void supportsAntPattern() {
        CorsOriginPolicy policy = new CorsOriginPolicy(List.of("http://192.168.*.*:*"));

        assertThat(policy.isAllowed("http://192.168.1.20:5173")).isTrue();
        assertThat(policy.isAllowed("http://10.0.0.5:5173")).isFalse();
    }

    @Test
    @DisplayName("显式配置 * 才放行任意来源，且能被自检查出来")
    void wildcardOnlyWhenExplicit() {
        CorsOriginPolicy policy = CorsOriginPolicy.fromCommaSeparated("*");

        assertThat(policy.allowsAnyOrigin()).isTrue();
        assertThat(policy.isAllowed("https://anything.example")).isTrue();
    }

    @Test
    @DisplayName("无 Origin 的请求放行：同源请求与非浏览器客户端不带该头")
    void nullOriginAllowed() {
        CorsOriginPolicy policy = new CorsOriginPolicy(List.of("https://a.example.com"));
        assertThat(policy.isAllowed(null)).isTrue();
        assertThat(policy.isAllowed("")).isTrue();
    }
}
