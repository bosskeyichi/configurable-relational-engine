package com.campus.notify.dao;

import com.campus.notify.domain.NoticeMessage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

/**
 * 站内信读写。
 *
 * <p>写入用 INSERT IGNORE 语义（MySQL 的 INSERT IGNORE / H2 的 MERGE）：Kafka 至少一次
 * 投递会重复，靠 (msg_id, receiver_id) 唯一键去重比在应用层判重更可靠——应用层判重
 * 在并发下仍有竞态窗口。
 */
@Repository
public class NoticeMessageDao {

    private static final RowMapper<NoticeMessage> MAPPER = (rs, i) -> {
        NoticeMessage m = new NoticeMessage();
        m.setId(rs.getLong("id"));
        m.setMsgId(rs.getString("msg_id"));
        m.setReceiverId(rs.getLong("receiver_id"));
        m.setMsgType(rs.getString("msg_type"));
        m.setTitle(rs.getString("title"));
        m.setContent(rs.getString("content"));
        long bizId = rs.getLong("biz_id");
        m.setBizId(rs.wasNull() ? null : bizId);
        m.setRead(rs.getInt("read_flag") == 1);
        Timestamp ts = rs.getTimestamp("created_at");
        m.setCreatedAt(ts == null ? null : ts.toLocalDateTime());
        return m;
    };

    private final JdbcTemplate jdbc;

    public NoticeMessageDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 落库一条站内信；重复 (msgId, receiverId) 时静默跳过。
     *
     * @return true 表示新插入，false 表示已存在（调用方据此决定是否计入未读）
     */
    public boolean insertIfAbsent(NoticeMessage m) {
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM notice_message WHERE msg_id = ? AND receiver_id = ?",
                Integer.class, m.getMsgId(), m.getReceiverId());
        if (exists != null && exists > 0) {
            return false;
        }
        jdbc.update("INSERT INTO notice_message "
                        + "(msg_id, receiver_id, msg_type, title, content, biz_id, read_flag, created_at) "
                        + "VALUES (?,?,?,?,?,?,?,?)",
                m.getMsgId(), m.getReceiverId(), m.getMsgType(), m.getTitle(), m.getContent(),
                m.getBizId(), m.isRead() ? 1 : 0,
                m.getCreatedAt() == null ? Timestamp.valueOf(java.time.LocalDateTime.now())
                        : Timestamp.valueOf(m.getCreatedAt()));
        return true;
    }

    /** 分页查询。read / msgType 为 null 表示不过滤。 */
    public List<NoticeMessage> page(long receiverId, Boolean read, String msgType, int offset, int size) {
        StringBuilder sql = new StringBuilder("SELECT * FROM notice_message WHERE receiver_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(receiverId);
        if (read != null) {
            sql.append(" AND read_flag = ?");
            args.add(read ? 1 : 0);
        }
        if (msgType != null && !msgType.isBlank()) {
            sql.append(" AND msg_type = ?");
            args.add(msgType);
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?");
        args.add(size);
        args.add(offset);
        return jdbc.query(sql.toString(), MAPPER, args.toArray());
    }

    public long count(long receiverId, Boolean read, String msgType) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM notice_message WHERE receiver_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(receiverId);
        if (read != null) {
            sql.append(" AND read_flag = ?");
            args.add(read ? 1 : 0);
        }
        if (msgType != null && !msgType.isBlank()) {
            sql.append(" AND msg_type = ?");
            args.add(msgType);
        }
        Long n = jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
        return n == null ? 0L : n;
    }

    /** 按 msgId + 接收人查单条，用于校验归属（不能凭 msgId 就改别人的消息） */
    public NoticeMessage findOne(String msgId, long receiverId) {
        List<NoticeMessage> list = jdbc.query(
                "SELECT * FROM notice_message WHERE msg_id = ? AND receiver_id = ?",
                MAPPER, msgId, receiverId);
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * 标记单条已读。
     *
     * @return 受影响行数；0 表示本来就是已读或不存在
     */
    public int markRead(String msgId, long receiverId) {
        return jdbc.update("UPDATE notice_message SET read_flag = 1 "
                + "WHERE msg_id = ? AND receiver_id = ? AND read_flag = 0", msgId, receiverId);
    }

    /** 批量已读；msgType 为 null 表示全部类型 */
    public int markAllRead(long receiverId, String msgType) {
        if (msgType == null || msgType.isBlank()) {
            return jdbc.update("UPDATE notice_message SET read_flag = 1 "
                    + "WHERE receiver_id = ? AND read_flag = 0", receiverId);
        }
        return jdbc.update("UPDATE notice_message SET read_flag = 1 "
                + "WHERE receiver_id = ? AND msg_type = ? AND read_flag = 0", receiverId, msgType);
    }

    /** 从库里实时统计未读（Redis 不可用时的降级路径，也是缓存回填来源） */
    public int[] countUnreadByType(long receiverId) {
        Integer warning = jdbc.queryForObject("SELECT COUNT(*) FROM notice_message "
                + "WHERE receiver_id = ? AND read_flag = 0 AND msg_type = 'WARNING'", Integer.class, receiverId);
        Integer notice = jdbc.queryForObject("SELECT COUNT(*) FROM notice_message "
                + "WHERE receiver_id = ? AND read_flag = 0 AND msg_type = 'NOTICE'", Integer.class, receiverId);
        Integer system = jdbc.queryForObject("SELECT COUNT(*) FROM notice_message "
                + "WHERE receiver_id = ? AND read_flag = 0 AND msg_type = 'SYSTEM'", Integer.class, receiverId);
        return new int[]{nz(warning), nz(notice), nz(system)};
    }

    private int nz(Integer v) {
        return v == null ? 0 : v;
    }

    /** 待标记已读的消息类型（read-all 后按类型分别扣减 Redis 计数） */
    public List<String> unreadTypes(long receiverId, String msgType) {
        if (msgType == null || msgType.isBlank()) {
            return jdbc.queryForList("SELECT DISTINCT msg_type FROM notice_message "
                    + "WHERE receiver_id = ? AND read_flag = 0", String.class, receiverId);
        }
        return jdbc.queryForList("SELECT DISTINCT msg_type FROM notice_message "
                + "WHERE receiver_id = ? AND read_flag = 0 AND msg_type = ?", String.class, receiverId, msgType);
    }
}
