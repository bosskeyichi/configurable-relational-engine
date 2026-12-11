package com.campus.notify;

import com.campus.notify.config.NotifyProperties;
import com.campus.notify.config.WsOriginPolicy;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * notification-service（:8087）。
 *
 * <p>本服务是系统里唯一持有 WebSocket 连接的服务（ADR-18）：realtime-service 只往
 * Kafka 发 {@code campus.ws.push}，由本服务消费后推帧。这样做的原因是 WebSocket 连接
 * 无法在多个无状态服务实例之间共享，一旦允许多个服务各自建连，网关会话粘滞与
 * 断线补偿就会失控。
 */
@SpringBootApplication
@EnableConfigurationProperties(NotifyProperties.class)
@EnableScheduling
public class NotificationServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotificationServiceApplication.class, args);
    }

    /**
     * WebSocket 允许来源策略。
     *
     * <p>做成 Bean 而不是在 WebSocketConfig 里 new：允许来源要在启动日志里能核对，
     * 也方便单测直接注入一份策略验证拒绝路径，不必拉起整个 Web 上下文。
     */
    @org.springframework.context.annotation.Bean
    public WsOriginPolicy wsOriginPolicy(NotifyProperties props) {
        WsOriginPolicy policy = new WsOriginPolicy(props.getWs().getAllowedOrigins());
        if (policy.getPatterns().isEmpty()) {
            org.slf4j.LoggerFactory.getLogger(NotificationServiceApplication.class)
                    .warn("未配置 WebSocket 允许来源（环境变量 {}），浏览器握手将全部被拒；"
                            + "部署到局域网/域名时必须显式设置", WsOriginPolicy.ENV_NAME);
        }
        return policy;
    }
}
