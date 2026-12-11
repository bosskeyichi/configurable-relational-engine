package com.campus.notify.service;

import com.campus.notify.config.NotifyProperties;
import com.campus.notify.dao.NoticeMessageDao;
import com.campus.notify.domain.UnreadCount;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 未读数统计。契约 §7.3 指定存储为 Redis Hash {@code notify:unread:{userId}}。
 *
 * <p>Redis 是热缓存而不是唯一事实源：缓存丢了就从 notice_message 重新数一遍。
 * 反过来把 Redis 当唯一源的话，一次 flushdb 就会让所有用户红点永久错乱，
 * 而站内信是"看漏了会出事"的功能，宁可慢一点也不能错。
 */
@Service
public class UnreadService {

    private static final Logger log = LoggerFactory.getLogger(UnreadService.class);

    private static final String FIELD_TOTAL = "total";
    private static final String FIELD_WARNING = "WARNING";
    private static final String FIELD_NOTICE = "NOTICE";
    private static final String FIELD_SYSTEM = "SYSTEM";

    private final StringRedisTemplate redis;
    private final NoticeMessageDao messageDao;
    private final NotifyProperties props;

    public UnreadService(StringRedisTemplate redis, NoticeMessageDao messageDao, NotifyProperties props) {
        this.redis = redis;
        this.messageDao = messageDao;
        this.props = props;
    }

    private String key(long receiverId) {
        return props.getUnread().getKeyPrefix() + receiverId;
    }

    /** 读未读数：先缓存，未命中回源数据库并回填缓存 */
    public UnreadCount get(long receiverId) {
        try {
            Map<Object, Object> entries = redis.opsForHash().entries(key(receiverId));
            if (entries != null && !entries.isEmpty()) {
                return new UnreadCount(toInt(entries.get(FIELD_WARNING)),
                        toInt(entries.get(FIELD_NOTICE)),
                        toInt(entries.get(FIELD_SYSTEM)));
            }
        } catch (Exception e) {
            log.warn("读未读缓存失败，降级查库 receiverId={}：{}", receiverId, e.getMessage());
            return fromDb(receiverId);
        }
        // 缓存缺失：可能是首次访问，也可能刚过期，都回源
        UnreadCount count = fromDb(receiverId);
        writeCache(receiverId, count);
        return count;
    }

    /** 新增一条未读时递增 */
    public void increment(long receiverId, String msgType) {
        try {
            String k = key(receiverId);
            String field = normalize(msgType);
            redis.opsForHash().increment(k, field, 1);
            redis.opsForHash().increment(k, FIELD_TOTAL, 1);
            redis.expire(k, java.time.Duration.ofSeconds(props.getUnread().getCacheTtlSeconds()));
        } catch (Exception e) {
            // 缓存失败不影响主流程：下次 get 时回源数据库会算对
            log.warn("递增未读缓存失败 receiverId={}：{}", receiverId, e.getMessage());
        }
    }

    /** 标记已读后递减；下限由 {@link UnreadCount#decrement} 兜住 */
    public void decrement(long receiverId, String msgType, int count) {
        if (count <= 0) {
            return;
        }
        try {
            String k = key(receiverId);
            String field = normalize(msgType);
            Long remain = redis.opsForHash().increment(k, field, -count);
            Long total = redis.opsForHash().increment(k, FIELD_TOTAL, -count);
            // Redis HINCRBY 允许负值，这里显式纠正，避免红点显示 -1
            if (remain != null && remain < 0) {
                redis.opsForHash().put(k, field, "0");
            }
            if (total != null && total < 0) {
                redis.opsForHash().put(k, FIELD_TOTAL, "0");
            }
        } catch (Exception e) {
            log.warn("递减未读缓存失败 receiverId={}：{}", receiverId, e.getMessage());
        }
    }

    /** 有未读变化后整体重算并覆盖缓存（read-all 这类批量操作用，比逐条递减更不容易错） */
    public UnreadCount refresh(long receiverId) {
        UnreadCount count = fromDb(receiverId);
        writeCache(receiverId, count);
        return count;
    }

    private UnreadCount fromDb(long receiverId) {
        int[] byType = messageDao.countUnreadByType(receiverId);
        return new UnreadCount(byType[0], byType[1], byType[2]);
    }

    private void writeCache(long receiverId, UnreadCount count) {
        try {
            String k = key(receiverId);
            redis.opsForHash().put(k, FIELD_TOTAL, String.valueOf(count.getTotal()));
            redis.opsForHash().put(k, FIELD_WARNING, String.valueOf(count.getWarning()));
            redis.opsForHash().put(k, FIELD_NOTICE, String.valueOf(count.getNotice()));
            redis.opsForHash().put(k, FIELD_SYSTEM, String.valueOf(count.getSystem()));
            redis.expire(k, java.time.Duration.ofSeconds(props.getUnread().getCacheTtlSeconds()));
        } catch (Exception e) {
            log.warn("写未读缓存失败 receiverId={}：{}", receiverId, e.getMessage());
        }
    }

    private String normalize(String msgType) {
        if ("WARNING".equalsIgnoreCase(msgType)) {
            return FIELD_WARNING;
        }
        if ("SYSTEM".equalsIgnoreCase(msgType)) {
            return FIELD_SYSTEM;
        }
        return FIELD_NOTICE;
    }

    private int toInt(Object v) {
        if (v == null) {
            return 0;
        }
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
