package com.campus.auth.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 设备会话登记、查询与撤销。
 *
 * <p>存在的理由：refresh token 只按 jti 存 Redis，令牌本身不带设备信息，
 * 因此既列不出"这个账号现在在哪几台设备上登录"，也没法只踢掉其中一台——
 * 唯一的粒度是 {@link TokenStore#kickAll(long, long)}（整账号全下）。设备维度补上这两件事。
 *
 * <p>键设计见 {@link DeviceRedisKeys}，全部带 userId 前缀，账号之间不共享任何一条设备记录。
 */
@Component
public class DeviceSessionStore {

    private static final Logger log = LoggerFactory.getLogger(DeviceSessionStore.class);

    /**
     * deviceId 允许的字符集。
     *
     * <p>它会被拼进 Redis 键，必须挡住 {@code :} 与空白：冒号会让
     * {@code auth:dev:info:{userId}:{deviceId}} 这类键发生串味，
     * 一台设备能读到另一台设备的记录。长度上限同时防止超长键。
     */
    private static final Pattern DEVICE_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");

    /** 客户端没传 deviceName 时的兜底显示名，避免设备列表出现空白行。 */
    private static final String DEFAULT_DEVICE_NAME = "未命名设备";

    private final StringRedisTemplate redisTemplate;
    private final TokenStore tokenStore;
    private final int maxSessions;
    private final long accessTtlSeconds;
    private final long refreshTtlSeconds;
    /**
     * 单会话开关：新登录顶掉该账号所有其它设备。
     *
     * <p><b>默认 true（默认顶替）</b>，由评审确认「希望默认就顶替」。
     *
     * <p>t53 首版默认 false（保持并存），理由是并存是既有契约、默认改顶替会让已登录用户
     * 被无声踢掉。那个理由本身成立，但结论被产品意图推翻：本项目面向「一人一台设备」的
     * 使用形态，并存反而让用户在多台设备上都留着会话、自己都记不清在哪登录过。
     *
     * <p><b>升级影响是真实的</b>：默认从 false 改 true 后，升级瞬间已登录的多台设备
     * 会在该账号下一次登录时被顶掉。这不是小改动，已写进部署文档「升级前须知」。
     * 需要并存语义的部署显式设 AUTH_DEVICE_SINGLE_SESSION=false。
     */
    private final boolean singleSession;

    public DeviceSessionStore(StringRedisTemplate redisTemplate, TokenStore tokenStore,
                              @org.springframework.beans.factory.annotation.Value(
                                      "${campus.auth.device.max-sessions:5}") int maxSessions,
                              @org.springframework.beans.factory.annotation.Value(
                                      "${campus.jwt.access-token-ttl-seconds:7200}") long accessTtlSeconds,
                              @org.springframework.beans.factory.annotation.Value(
                                      "${campus.jwt.refresh-token-ttl-seconds:604800}") long refreshTtlSeconds,
                              @org.springframework.beans.factory.annotation.Value(
                                      "${campus.auth.device.single-session:true}") boolean singleSession) {
        this.redisTemplate = redisTemplate;
        this.tokenStore = tokenStore;
        this.maxSessions = maxSessions;
        this.accessTtlSeconds = accessTtlSeconds;
        this.refreshTtlSeconds = refreshTtlSeconds;
        this.singleSession = singleSession;
    }

    /** 一次登录登记所需的输入。 */
    public record Registration(long userId, String deviceId, String deviceName, String platform,
                               String ip, String userAgent, String accessJti, String refreshJti,
                               long accessTtlSeconds, long refreshTtlSeconds) {
    }

    /**
     * 登记结果。
     *
     * @param session         登记后的设备会话
     * @param evictedDeviceId 因超出并发上限被挤下线的设备；没有挤掉任何设备时为 null
     */
    public record Registered(DeviceSession session, String evictedDeviceId) {
    }

    /**
     * 登记一次登录，必要时按上限挤掉最久未活跃的设备。
     *
     * <p>超限行为写死为"踢最旧、保留新登录"：另一种做法是拒绝新登录，
     * 但那会让用户在自己已登录的设备上被锁在门外，而设备管理的目的正是让人能随时用新设备。
     * 上限值 {@code campus.auth.device.max-sessions} ≤ 0 表示不限制。
     *
     * <p>Redis 不可用时只告警不阻断登录：令牌本身由 JWT 签名保证有效，
     * 设备列表与定点撤销在该窗口内不可用（与 TokenStore 的既有降级口径一致）。
     */
    public Registered register(Registration reg) {
        String deviceId = normalizeDeviceId(reg.deviceId());
        long now = System.currentTimeMillis();
        long firstLoginAt = now;
        String evicted = null;
        try {
            String setKey = DeviceRedisKeys.deviceSet(reg.userId());
            Set<String> existing = redisTemplate.opsForSet().members(setKey);
            if (existing == null) {
                existing = Set.of();
            }
            if (!existing.contains(deviceId)) {
                // 单会话开启时先顶掉全部旧设备，再看上限。
                // 顶替必须在写入新设备之前：先写后顶会把刚登记的这一台也撤掉。
                if (singleSession) {
                    evicted = revokeOthers(reg.userId(), existing, deviceId);
                } else {
                    evicted = evictIfFull(reg.userId(), existing);
                }
            } else {
                Object previous = redisTemplate.opsForHash().get(
                        DeviceRedisKeys.deviceInfo(reg.userId(), deviceId), "firstLoginAt");
                firstLoginAt = parseLong(previous, now);
            }

            Map<String, String> info = new java.util.LinkedHashMap<>();
            info.put("deviceId", deviceId);
            info.put("deviceName", blankToDefault(reg.deviceName(), DEFAULT_DEVICE_NAME));
            info.put("platform", blankToDefault(reg.platform(), "unknown"));
            info.put("firstLoginAt", String.valueOf(firstLoginAt));
            info.put("lastActiveAt", String.valueOf(now));
            info.put("lastIp", nullSafe(reg.ip()));
            info.put("userAgent", truncate(reg.userAgent(), 255));

            String infoKey = DeviceRedisKeys.deviceInfo(reg.userId(), deviceId);
            Duration infoTtl = Duration.ofSeconds(Math.max(1, reg.refreshTtlSeconds()));
            redisTemplate.opsForHash().putAll(infoKey, info);
            redisTemplate.expire(infoKey, infoTtl);

            redisTemplate.opsForSet().add(setKey, deviceId);
            redisTemplate.expire(setKey, infoTtl);

            String refreshKey = DeviceRedisKeys.deviceRefresh(reg.userId(), deviceId);
            redisTemplate.opsForValue().set(refreshKey, nullSafe(reg.refreshJti()), infoTtl);
            if (reg.refreshJti() != null) {
                redisTemplate.opsForValue().set(DeviceRedisKeys.refreshOwner(reg.refreshJti()),
                        deviceId, infoTtl);
            }
            Duration accessTtl = Duration.ofSeconds(Math.max(1, reg.accessTtlSeconds()));
            String accessKey = DeviceRedisKeys.deviceAccess(reg.userId(), deviceId);
            redisTemplate.opsForValue().set(accessKey, nullSafe(reg.accessJti()), accessTtl);
            if (reg.accessJti() != null) {
                redisTemplate.opsForValue().set(DeviceRedisKeys.accessOwner(reg.accessJti()),
                        deviceId, accessTtl);
            }

            DeviceSession session = new DeviceSession(deviceId, info.get("deviceName"),
                    info.get("platform"), firstLoginAt, now, info.get("lastIp"), info.get("userAgent"));
            return new Registered(session, evicted);
        } catch (RuntimeException e) {
            log.error("Redis 不可用，设备会话登记失败（设备列表与定点撤销在该窗口内不可用） userId={} err={}",
                    reg.userId(), e.getMessage());
            DeviceSession session = new DeviceSession(deviceId,
                    blankToDefault(reg.deviceName(), DEFAULT_DEVICE_NAME),
                    blankToDefault(reg.platform(), "unknown"), now, now, reg.ip(), reg.userAgent());
            return new Registered(session, evicted);
        }
    }

    /**
     * 单会话顶替：撤销该账号下除"即将登记的这台"之外的全部设备。
     *
     * <h3>为什么走 revoke 而不是 clearAll 或 kickAll</h3>
     * 三者的区别是本方法存在的全部理由：
     * <ul>
     *   <li>{@link #revoke} —— 拉黑 access jti + 作废 refresh jti <b>并写撤销标记</b>。
     *       标记让被顶替设备的旧 refresh 再来时被判为"已撤销"（20003，只拒这一次），
     *       而不是落进重放判定把整个账号踢下线。</li>
     *   <li>{@link #clearAll} —— 只清记录<b>不写标记</b>，用于强制下线/账号禁用。
     *       那里用户应当能立刻重新登录，写标记会让历史 refresh 永久失效。</li>
     *   <li>{@code TokenStore.kickAll} —— 账号级失效，会把新登录的这台也踢掉。</li>
     * </ul>
     *
     * <p>用错任一个都会踩 t4 踩过的坑：被顶替的设备再刷新一次，整个账号被判重放而登不进去。
     *
     * @param excludeDeviceId 即将登记的 deviceId（不在 existing 里，但仍显式排除以防复用）
     * @return 最后一个被顶替的 deviceId，供出参说明"顶掉了谁"；没有顶替时为 null
     */
    private String revokeOthers(long userId, Set<String> existing, String excludeDeviceId) {
        String last = null;
        for (String other : existing) {
            if (other == null || other.equals(excludeDeviceId)) {
                continue;
            }
            try {
                revoke(userId, other);
                last = other;
            } catch (RuntimeException e) {
                // 单台顶替失败不阻断本次登录：新会话已经签发，用户至少能用。
                // 但必须告警——留下的那台会与新会话并存，是安全口径的破口。
                log.error("单会话顶替失败 userId={} staleDevice={} err={}",
                        userId, other, e.getMessage());
            }
        }
        return last;
    }

    /**
     * 列出账号下所有在线设备，按最近活跃时间倒序（最近用过的排前面）。
     *
     * <p>Redis 不可用时返回空列表：接口给出"查不到"比抛 500 更符合调用方预期，
     * 且此时本来就没有可靠的设备数据可给。
     */
    public List<DeviceSession> list(long userId) {
        try {
            Set<String> ids = redisTemplate.opsForSet().members(DeviceRedisKeys.deviceSet(userId));
            if (ids == null || ids.isEmpty()) {
                return List.of();
            }
            List<DeviceSession> sessions = new ArrayList<>(ids.size());
            for (String deviceId : ids) {
                Map<Object, Object> info = redisTemplate.opsForHash()
                        .entries(DeviceRedisKeys.deviceInfo(userId, deviceId));
                if (info == null || info.isEmpty()) {
                    continue;
                }
                sessions.add(toSession(deviceId, info));
            }
            sessions.sort((a, b) -> Long.compare(b.lastActiveAt(), a.lastActiveAt()));
            return sessions;
        } catch (RuntimeException e) {
            log.error("Redis 不可用，设备列表查询降级为空 userId={} err={}", userId, e.getMessage());
            return List.of();
        }
    }

    /**
     * 撤销一台设备：拉黑它的 access jti，作废它的 refresh jti 并打上"已撤销"标记。
     *
     * <p>为什么要单独打撤销标记：被撤销设备的旧 refresh 再来时，如果只表现为"消费失败"，
     * 会落进重放判定并触发整账号下线，把同账号其它设备一起踢掉。标记让重放判定能区分
     * "这台设备是被撤销的"与"这个令牌是被偷来重放的"。
     *
     * @return true 表示该设备确实存在并已撤销；false 表示账号下没有这台设备
     */
    public boolean revoke(long userId, String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return false;
        }
        String normalized = deviceId.trim();
        try {
            boolean present = Boolean.TRUE.equals(
                    redisTemplate.opsForSet().isMember(DeviceRedisKeys.deviceSet(userId), normalized));
            String accessKey = DeviceRedisKeys.deviceAccess(userId, normalized);
            String refreshKey = DeviceRedisKeys.deviceRefresh(userId, normalized);
            String accessJti = redisTemplate.opsForValue().get(accessKey);
            String refreshJti = redisTemplate.opsForValue().get(refreshKey);
            if (!present && accessJti == null && refreshJti == null) {
                return false;
            }

            if (accessJti != null && !accessJti.isBlank()) {
                Long ttl = redisTemplate.getExpire(accessKey);
                long seconds = ttl == null || ttl <= 0 ? 1 : ttl;
                // 走 TokenStore：黑名单键与"删除有效令牌登记"两件事必须一起做，
                // 这里自己拼键会让两条路径的语义漂移
                tokenStore.blacklist(accessJti, seconds);
                redisTemplate.delete(DeviceRedisKeys.accessOwner(accessJti));
            }
            if (refreshJti != null && !refreshJti.isBlank()) {
                // 撤销标记的存活时间取该 refresh 的剩余有效期：短了挡不住后来的重放，
                // 长了会在 Redis 里堆一批永远不会被查到的键
                Long refreshTtl = redisTemplate.getExpire(refreshKeyOf(refreshJti));
                Duration markerTtl = refreshTtl == null || refreshTtl <= 0
                        ? Duration.ofDays(7) : Duration.ofSeconds(refreshTtl);
                redisTemplate.delete(refreshKeyOf(refreshJti));
                redisTemplate.opsForValue().set(DeviceRedisKeys.revokedRefresh(refreshJti), "1", markerTtl);
                redisTemplate.delete(DeviceRedisKeys.refreshOwner(refreshJti));
            }

            redisTemplate.delete(accessKey);
            redisTemplate.delete(refreshKey);
            redisTemplate.delete(DeviceRedisKeys.deviceInfo(userId, normalized));
            redisTemplate.opsForSet().remove(DeviceRedisKeys.deviceSet(userId), normalized);
            log.info("设备已撤销 userId={} deviceId={}", userId, normalized);
            return true;
        } catch (RuntimeException e) {
            // 撤销是安全动作，失败必须让调用方知道；静默成功等于告诉用户"已下线"而实际没下线
            log.error("Redis 不可用，设备撤销失败 userId={} deviceId={} err={}",
                    userId, normalized, e.getMessage());
            throw new com.campus.common.exception.BizException(
                    com.campus.common.api.ErrorCode.DOWNSTREAM_UNAVAILABLE, "设备撤销失败：缓存服务不可用");
        }
    }

    /** 刷新令牌是否来自已撤销的设备。Redis 不可用时返回 false 并告警（签名本身仍由 JWT 保证）。 */
    public boolean isRefreshRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(DeviceRedisKeys.revokedRefresh(jti)));
        } catch (RuntimeException e) {
            log.error("Redis 不可用，撤销标记查询降级为未撤销 jti={} err={}", jti, e.getMessage());
            return false;
        }
    }

    /** 该 refresh jti 属于哪台设备；没有登记时返回 null（旧令牌或设备登记已过期）。 */
    public String deviceIdOfRefresh(String jti) {
        return readOwner(DeviceRedisKeys.refreshOwner(jti), "refresh", jti);
    }

    /** 该 access jti 属于哪台设备；没有登记时返回 null。 */
    public String deviceIdOfAccess(String jti) {
        return readOwner(DeviceRedisKeys.accessOwner(jti), "access", jti);
    }

    /**
     * 刷新时更新设备的最近活跃时间。
     *
     * <p>不续期 deviceSet 的 TTL 之外还要重写 lastActiveAt：设备列表按它排序，
     * 不更新的话长期在线的设备会被排到最后，超限时先被挤掉。
     */
    public void touch(long userId, String deviceId, String ip, String userAgent) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        try {
            String infoKey = DeviceRedisKeys.deviceInfo(userId, deviceId);
            Boolean exists = redisTemplate.hasKey(infoKey);
            if (!Boolean.TRUE.equals(exists)) {
                return;
            }
            redisTemplate.opsForHash().put(infoKey, "lastActiveAt", String.valueOf(System.currentTimeMillis()));
            if (ip != null && !ip.isBlank()) {
                redisTemplate.opsForHash().put(infoKey, "lastIp", ip);
            }
            if (userAgent != null && !userAgent.isBlank()) {
                redisTemplate.opsForHash().put(infoKey, "userAgent", truncate(userAgent, 255));
            }
        } catch (RuntimeException e) {
            log.warn("Redis 不可用，设备活跃时间未更新 userId={} deviceId={} err={}",
                    userId, deviceId, e.getMessage());
        }
    }

    /**
     * 登出时解绑当前 access jti 的设备归属。
     *
     * <p>只解绑不撤销：同一台设备上其它标签页的令牌不受影响，登出只应作用在当前这条会话上。
     */
    public void unbindAccess(long userId, String accessJti) {
        if (accessJti == null || accessJti.isBlank()) {
            return;
        }
        try {
            String deviceId = redisTemplate.opsForValue().get(DeviceRedisKeys.accessOwner(accessJti));
            redisTemplate.delete(DeviceRedisKeys.accessOwner(accessJti));
            if (deviceId != null) {
                String deviceAccessKey = DeviceRedisKeys.deviceAccess(userId, deviceId);
                // 只有当前设备记录的还是这条 jti 时才删：设备可能已经重新登录过，
                // 无脑删会把新会话的归属抹掉，那台设备就再也踢不掉了
                String current = redisTemplate.opsForValue().get(deviceAccessKey);
                if (accessJti.equals(current)) {
                    redisTemplate.delete(deviceAccessKey);
                }
            }
        } catch (RuntimeException e) {
            log.warn("Redis 不可用，登出解绑设备归属失败 jti={} err={}", accessJti, e.getMessage());
        }
    }

    /**
     * 清空账号下的全部设备记录（管理员强制下线、账号禁用时使用）。
     *
     * <p>与 {@link #revoke} 的区别：这里不写撤销标记。强制下线后用户应当能立刻重新登录，
     * 而撤销标记会把该设备的历史 refresh 永久判为"已撤销"。
     *
     * <p>不清的话设备列表会留下"已下线但仍显示在线"的幽灵记录，
     * 用户下次登录看到自己从没登录过的设备，也就无法判断是否需要处理。
     *
     * @return 清理掉的设备数
     */
    public int clearAll(long userId) {
        try {
            Set<String> ids = redisTemplate.opsForSet().members(DeviceRedisKeys.deviceSet(userId));
            if (ids == null || ids.isEmpty()) {
                redisTemplate.delete(DeviceRedisKeys.deviceSet(userId));
                return 0;
            }
            int cleared = 0;
            for (String deviceId : ids) {
                String accessJti = redisTemplate.opsForValue()
                        .get(DeviceRedisKeys.deviceAccess(userId, deviceId));
                if (accessJti != null && !accessJti.isBlank()) {
                    redisTemplate.delete(DeviceRedisKeys.accessOwner(accessJti));
                }
                String refreshJti = redisTemplate.opsForValue()
                        .get(DeviceRedisKeys.deviceRefresh(userId, deviceId));
                if (refreshJti != null && !refreshJti.isBlank()) {
                    redisTemplate.delete(DeviceRedisKeys.refreshOwner(refreshJti));
                }
                redisTemplate.delete(DeviceRedisKeys.deviceAccess(userId, deviceId));
                redisTemplate.delete(DeviceRedisKeys.deviceRefresh(userId, deviceId));
                redisTemplate.delete(DeviceRedisKeys.deviceInfo(userId, deviceId));
                cleared++;
            }
            redisTemplate.delete(DeviceRedisKeys.deviceSet(userId));
            log.info("已清空账号设备记录 userId={} count={}", userId, cleared);
            return cleared;
        } catch (RuntimeException e) {
            log.error("Redis 不可用，设备记录清理失败 userId={} err={}", userId, e.getMessage());
            return 0;
        }
    }

    /**
     * 刷新后把设备当前持有的 access/refresh jti 换成新签发的那一对。
     *
     * <p>不做这一步的话，设备记录里留的还是登录时的旧 jti：
     * 旧 access 自然过期后撤销该设备只会拉黑一个早已无效的 jti，
     * 新签发的 access 依旧能用到自然过期，撤销等于失效。
     */
    public void rebindTokens(long userId, String deviceId, String accessJti, String refreshJti,
                             long accessTtlSeconds, long refreshTtlSeconds) {
        try {
            Duration refreshTtl = Duration.ofSeconds(Math.max(1, refreshTtlSeconds));
            String oldRefresh = redisTemplate.opsForValue().get(DeviceRedisKeys.deviceRefresh(userId, deviceId));
            if (oldRefresh != null && !oldRefresh.isBlank()) {
                redisTemplate.delete(DeviceRedisKeys.refreshOwner(oldRefresh));
            }
            redisTemplate.opsForValue().set(DeviceRedisKeys.deviceRefresh(userId, deviceId),
                    nullSafe(refreshJti), refreshTtl);
            if (refreshJti != null && !refreshJti.isBlank()) {
                redisTemplate.opsForValue().set(DeviceRedisKeys.refreshOwner(refreshJti),
                        deviceId, refreshTtl);
            }

            Duration accessTtl = Duration.ofSeconds(Math.max(1, accessTtlSeconds));
            String oldAccess = redisTemplate.opsForValue().get(DeviceRedisKeys.deviceAccess(userId, deviceId));
            if (oldAccess != null && !oldAccess.isBlank()) {
                redisTemplate.delete(DeviceRedisKeys.accessOwner(oldAccess));
            }
            redisTemplate.opsForValue().set(DeviceRedisKeys.deviceAccess(userId, deviceId),
                    nullSafe(accessJti), accessTtl);
            if (accessJti != null && !accessJti.isBlank()) {
                redisTemplate.opsForValue().set(DeviceRedisKeys.accessOwner(accessJti),
                        deviceId, accessTtl);
            }
        } catch (RuntimeException e) {
            log.warn("Redis 不可用，设备令牌归属未更新 userId={} deviceId={} err={}",
                    userId, deviceId, e.getMessage());
        }
    }

    public int getMaxSessions() {
        return maxSessions;
    }

    /** 单会话是否开启。出参用它告诉前端"这台设备是否独占"。 */
    public boolean isSingleSession() {
        return singleSession;
    }

    /** 与 JWT 配置同源的 access 有效期，供调用方在登记/重绑时复用，避免两处各写一份。 */
    public long getAccessTtlSeconds() {
        return accessTtlSeconds;
    }

    public long getRefreshTtlSeconds() {
        return refreshTtlSeconds;
    }

    // ------------------------------------------------------------------ 私有

    /** 超出上限时挑最久未活跃的一台踢掉，返回被踢的 deviceId。 */
    private String evictIfFull(long userId, Set<String> existing) {
        if (maxSessions <= 0 || existing.isEmpty() || existing.size() < maxSessions) {
            return null;
        }
        String victim = null;
        long victimActiveAt = Long.MAX_VALUE;
        for (String deviceId : existing) {
            Map<Object, Object> info = redisTemplate.opsForHash()
                    .entries(DeviceRedisKeys.deviceInfo(userId, deviceId));
            // 元信息已过期但集合里还留着的僵尸成员，活跃时间按 0 处理，优先清理
            long activeAt = info == null || info.isEmpty()
                    ? 0L : parseLong(info.get("lastActiveAt"), 0L);
            if (activeAt < victimActiveAt) {
                victimActiveAt = activeAt;
                victim = deviceId;
            }
        }
        if (victim == null) {
            return null;
        }
        try {
            revoke(userId, victim);
        } catch (RuntimeException e) {
            // 挤下线失败不能连带把这次登录也判失败：用户此刻要的是"能登进去"，
            // 挤不掉的旧会话留到它自己的令牌过期为止，比让登录直接报错影响小
            log.error("并发上限挤下线失败，本次登录继续 userId={} deviceId={} err={}",
                    userId, victim, e.getMessage());
        }
        log.info("并发会话数达到上限 {}，挤下最久未活跃设备 userId={} deviceId={}",
                maxSessions, userId, victim);
        return victim;
    }

    private String readOwner(String key, String kind, String jti) {
        try {
            return redisTemplate.opsForValue().get(key);
        } catch (RuntimeException e) {
            log.error("Redis 不可用，{} 设备归属查询失败 jti={} err={}", kind, jti, e.getMessage());
            return null;
        }
    }

    private static DeviceSession toSession(String deviceId, Map<Object, Object> info) {
        return new DeviceSession(deviceId,
                str(info.get("deviceName"), DEFAULT_DEVICE_NAME),
                str(info.get("platform"), "unknown"),
                parseLong(info.get("firstLoginAt"), 0L),
                parseLong(info.get("lastActiveAt"), 0L),
                str(info.get("lastIp"), null),
                str(info.get("userAgent"), null));
    }

    /** 非法或缺失的 deviceId 一律重新生成：不合规的标识会污染 Redis 键空间。 */
    private static String normalizeDeviceId(String raw) {
        if (raw != null && DEVICE_ID_PATTERN.matcher(raw.trim()).matches()) {
            return raw.trim();
        }
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static String refreshKeyOf(String jti) {
        // 与 TokenStore 的 refresh 键保持一致；两边各拼一次容易漂移，集中在这一处
        return "auth:refresh:" + jti;
    }

    private static String blankToDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String str(Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }

    private static long parseLong(Object value, long fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
