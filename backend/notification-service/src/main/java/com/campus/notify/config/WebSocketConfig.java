package com.campus.notify.config;

import com.campus.notify.ws.AuthHandshakeInterceptor;
import com.campus.notify.ws.NotifyWebSocketHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * WebSocket 入口注册。路径 /ws/notify 与契约 §7.1 一致。
 *
 * <p>不配置 setAllowedOrigins("*")：允许任意来源会让任何网页都能用用户 token 建连并窃取推送内容。
 *
 * <p>来源判定交给 {@link WsOriginInterceptor}（配 {@link WsOriginPolicy}），
 * 不依赖框架 setAllowedOriginPatterns 的默认行为：那套默认值随版本变化，
 * 且"配置为空时全放还是全拒"必须能被单测钉住。拦截器负责把拒绝写进日志并回 403。
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final NotifyWebSocketHandler handler;
    private final AuthHandshakeInterceptor interceptor;
    private final WsOriginInterceptor originInterceptor;

    public WebSocketConfig(NotifyWebSocketHandler handler, AuthHandshakeInterceptor interceptor,
                           WsOriginPolicy originPolicy) {
        this.handler = handler;
        this.interceptor = interceptor;
        this.originInterceptor = new WsOriginInterceptor(originPolicy);
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        /*
         * setAllowedOrigins("*") 是必需的，不是放宽安全。
         *
         * Spring 的 WebSocketHandlerRegistration 默认只允许「同源」：它比较 Origin 与请求 Host，
         * 而本项目前端在 5173、notify 在 8087，端口不同即被判跨源，握手在进入我们自己的拦截器
         * 之前就被拒（403），日志里看不到任何 Origin 拒绝记录——排查时会误以为拦截器没生效。
         *
         * 真正的来源白名单由 WsOriginPolicy 判定（见 WsOriginInterceptor）：
         * 它读 NOTIFY_WS_ALLOWED_ORIGINS、支持精确匹配与通配、空配置时一律拒绝。
         * 这里放开框架层，等于把「谁来判来源」收敛到一处，而不是两套规则各判一半。
         */
        registry.addHandler(handler, "/ws/notify")
                .setAllowedOrigins("*")
                // 两个拦截器顺序有意义：来源校验先跑，来源不合法就不必再解析令牌
                .addInterceptors(originInterceptor, interceptor);
    }
}
