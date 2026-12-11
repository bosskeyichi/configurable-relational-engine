package com.campus.notify.ws;

import com.campus.notify.config.NotifyProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * WebSocket 连接注册表 —— 本服务是系统里唯一的 WS 服务端（ADR-18）。
 *
 * <p>关键约束：
 * <ul>
 *   <li>一个用户允许有多个连接（多标签页 / 手机+电脑），推送要广播到该用户所有连接；</li>
 *   <li>连接上限按<b>连接数</b>而非用户数计，因为内存压力取决于连接数；</li>
 *   <li>发送必须串行化：Spring 的 WebSocketSession 不是线程安全的，
 *       并发 sendMessage 会抛 IllegalStateException 甚至丢帧，因此按 session 加锁；</li>
 *   <li>后台线程定期清理心跳超时的连接，否则半开连接会一直占着配额。</li>
 * </ul>
 */
@Component
public class WsSessionRegistry {

    private static final Logger log = LoggerFactory.getLogger(WsSessionRegistry.class);

    private final NotifyProperties props;
    /** userId -> sessions。用 Set 而非单个 session，支持多端同时在线 */
    private final Map<Long, Set<WebSocketSession>> byUser = new ConcurrentHashMap<>();
    /** sessionId -> 最后活跃时间戳，心跳与任意上行帧都刷新 */
    private final Map<String, Long> lastActive = new ConcurrentHashMap<>();
    private final AtomicInteger connectionCount = new AtomicInteger(0);
    private final ScheduledExecutorService reaper = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ws-heartbeat-reaper");
        t.setDaemon(true);
        return t;
    });

    public WsSessionRegistry(NotifyProperties props) {
        this.props = props;
        long interval = props.getWs().getReaperIntervalMs();
        reaper.scheduleWithFixedDelay(this::evictIdle, interval, interval, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    public void shutdown() {
        reaper.shutdownNow();
    }

    /**
     * 注册连接。
     *
     * @return false 表示已达连接上限，调用方应关闭该连接
     */
    public boolean register(long userId, WebSocketSession session) {
        if (connectionCount.get() >= props.getWs().getMaxConnections()) {
            log.warn("WebSocket 连接数达上限 {}，拒绝 userId={}", props.getWs().getMaxConnections(), userId);
            return false;
        }
        byUser.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet()).add(session);
        lastActive.put(session.getId(), System.currentTimeMillis());
        connectionCount.incrementAndGet();
        log.info("WS 连接建立 userId={} sessionId={} 当前连接数={}", userId, session.getId(), connectionCount.get());
        return true;
    }

    public void unregister(long userId, WebSocketSession session) {
        Set<WebSocketSession> sessions = byUser.get(userId);
        if (sessions != null) {
            sessions.remove(session);
            if (sessions.isEmpty()) {
                byUser.remove(userId);
            }
        }
        lastActive.remove(session.getId());
        connectionCount.decrementAndGet();
        log.info("WS 连接关闭 userId={} sessionId={} 当前连接数={}", userId, session.getId(), connectionCount.get());
    }

    /** 收到任何上行帧都刷新活跃时间（PING 与业务帧都算） */
    public void touch(WebSocketSession session) {
        lastActive.put(session.getId(), System.currentTimeMillis());
    }

    /**
     * 给指定用户推一帧。用户不在线不算错误——站内信已落库，重连后靠 §7.3 补偿。
     *
     * @return 实际成功推送的连接数
     */
    public int sendToUser(long userId, String json) {
        Set<WebSocketSession> sessions = byUser.get(userId);
        if (sessions == null || sessions.isEmpty()) {
            return 0;
        }
        int ok = 0;
        for (WebSocketSession session : new ArrayList<>(sessions)) {
            if (send(session, json)) {
                ok++;
            }
        }
        return ok;
    }

    /** 广播给多个用户，返回成功帧数 */
    public int sendToUsers(List<Long> userIds, String json) {
        int ok = 0;
        for (Long userId : userIds) {
            ok += sendToUser(userId, json);
        }
        return ok;
    }

    private boolean send(WebSocketSession session, String json) {
        if (!session.isOpen()) {
            return false;
        }
        // WebSocketSession 非线程安全：同一连接上的并发写必须串行，否则会抛异常或截断帧
        synchronized (session) {
            try {
                session.sendMessage(new TextMessage(json));
                return true;
            } catch (IOException | IllegalStateException e) {
                log.warn("推送失败 sessionId={}：{}", session.getId(), e.getMessage());
                return false;
            }
        }
    }

    /** 清理心跳超时连接；60s 无任何上行帧即断开（契约 §7.1） */
    private void evictIdle() {
        long timeout = props.getWs().getHeartbeatTimeoutMs();
        long now = System.currentTimeMillis();
        List<String> idle = new ArrayList<>();
        lastActive.forEach((sessionId, ts) -> {
            if (now - ts > timeout) {
                idle.add(sessionId);
            }
        });
        if (idle.isEmpty()) {
            return;
        }
        byUser.forEach((userId, sessions) -> {
            for (WebSocketSession session : new ArrayList<>(sessions)) {
                if (idle.contains(session.getId())) {
                    try {
                        session.close(new org.springframework.web.socket.CloseStatus(1001, "heartbeat timeout"));
                    } catch (IOException ignore) {
                        // 关闭失败也要清理注册表，否则配额永久泄漏
                    }
                    unregister(userId, session);
                }
            }
        });
        log.info("清理心跳超时连接 {} 个，当前连接数={}", idle.size(), connectionCount.get());
    }

    public int getConnectionCount() {
        return connectionCount.get();
    }

    public int getUserCount() {
        return byUser.size();
    }
}
