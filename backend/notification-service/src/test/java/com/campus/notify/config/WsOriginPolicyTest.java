package com.campus.notify.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * WebSocket 握手来源策略。
 *
 * <p>允许来源从硬编码 localhost 改为环境变量注入后，"没配的时候是什么行为"
 * 必须由测试钉死：这决定了换设备/换域名部署时，实时通知是"连不上并报出原因"
 * 还是"悄悄放开给任意站点"。
 */
class WsOriginPolicyTest {

    @Test
    @DisplayName("未配置来源：浏览器握手一律拒绝，且提示里点名环境变量")
    void emptyConfigRejectsBrowserOrigins() {
        WsOriginPolicy policy = new WsOriginPolicy(List.of());

        assertThat(policy.isAllowed("http://192.168.1.20:5173")).isFalse();
        assertThat(policy.isAllowed("http://localhost:5173"))
                .as("不再有写死的 localhost 白名单").isFalse();
        assertThat(policy.describeDenial("http://192.168.1.20:5173"))
                .contains(WsOriginPolicy.ENV_NAME);
    }

    @Test
    @DisplayName("无 Origin 的客户端放行：非浏览器客户端不带该头，不可能冒用他人网页身份")
    void nullOriginAllowed() {
        assertThat(new WsOriginPolicy(List.of()).isAllowed(null)).isTrue();
        assertThat(new WsOriginPolicy(List.of()).isAllowed("  ")).isTrue();
    }

    @Test
    @DisplayName("环境变量注入的多条来源逐个生效")
    void configuredOriginsAllowed() {
        WsOriginPolicy policy = new WsOriginPolicy(List.of(
                "http://192.168.1.20:5173", "https://rel.example.com"));

        assertThat(policy.isAllowed("http://192.168.1.20:5173")).isTrue();
        assertThat(policy.isAllowed("https://rel.example.com")).isTrue();
        assertThat(policy.isAllowed("https://other.example.com")).isFalse();
    }

    @Test
    @DisplayName("支持通配：一台机器上多个端口/子域不必逐条枚举")
    void wildcardPattern() {
        WsOriginPolicy policy = new WsOriginPolicy(List.of("http://192.168.1.*:*", "https://*.example.com"));

        assertThat(policy.isAllowed("http://192.168.1.31:8080")).isTrue();
        assertThat(policy.isAllowed("https://a.example.com")).isTrue();
        assertThat(policy.isAllowed("http://192.168.2.31:8080")).isFalse();
    }

    @Test
    @DisplayName("空白项被忽略：环境变量末尾多一个逗号不会把空串当成允许来源")
    void blankEntriesIgnored() {
        WsOriginPolicy policy = new WsOriginPolicy(java.util.Arrays.asList(
                "https://rel.example.com", " ", null));

        assertThat(policy.getPatterns()).containsExactly("https://rel.example.com");
        assertThat(policy.isAllowed("")).as("空 Origin 仍按无 Origin 处理").isTrue();
    }
}
