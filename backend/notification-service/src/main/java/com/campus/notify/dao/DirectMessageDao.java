package com.campus.notify.dao;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 点对点消息（{@code campus_notify.direct_message}）的数据访问。
 *
 * <p>所有查询都带 {@code scene_id}：三场景各有自己的通讯录，校园的张三和企业的张三
 * 是两个不同的人，消息不能串场。
 */
@Repository
public class DirectMessageDao {

    private final JdbcTemplate jdbc;

    public DirectMessageDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 落一条消息，返回主键。 */
    public long insert(String sceneId, long senderId, String senderName, long receiverId,
                       String receiverName, String content) {
        Long id = jdbc.queryForObject(
                "INSERT INTO direct_message (scene_id, sender_id, sender_name, receiver_id, receiver_name, content) "
                        + "VALUES (?,?,?,?,?,?) RETURNING id",
                Long.class, sceneId, senderId, senderName, receiverId, receiverName, content);
        return id == null ? 0L : id;
    }

    /**
     * 与某人的对话（双向），按时间倒序分页。
     *
     * <p>一条 SQL 查双向而不是查两次再合并：合并要处理两页交错排序，
     * 分页边界会错位。
     */
    public List<Map<String, Object>> conversation(String sceneId, long selfId, long peerId,
                                                  int offset, int size) {
        return jdbc.query(
                "SELECT id, sender_id, sender_name, receiver_id, receiver_name, content, read_flag, created_at "
                        + "FROM direct_message "
                        + "WHERE scene_id = ? AND ((sender_id = ? AND receiver_id = ?) OR (sender_id = ? AND receiver_id = ?)) "
                        + "ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("senderId", rs.getLong("sender_id"));
                    m.put("senderName", rs.getString("sender_name"));
                    m.put("receiverId", rs.getLong("receiver_id"));
                    m.put("receiverName", rs.getString("receiver_name"));
                    m.put("content", rs.getString("content"));
                    m.put("read", rs.getInt("read_flag") == 1);
                    m.put("createdAt", rs.getTimestamp("created_at").toLocalDateTime().toString().replace('T', ' '));
                    m.put("mine", rs.getLong("sender_id") == selfId);
                    return m;
                },
                sceneId, selfId, peerId, peerId, selfId, size, offset);
    }

    /**
     * 会话列表：每个对端取最后一条消息 + 未读数。
     *
     * <p>用窗口函数一次算完，而不是「先查所有对端再逐个查最后一条」——
     * 后者在会话多时是 N+1。
     */
    public List<Map<String, Object>> conversations(String sceneId, long selfId) {
        return jdbc.query(
                "WITH pair AS ("
                        + "  SELECT CASE WHEN sender_id = ? THEN receiver_id ELSE sender_id END AS peer_id,"
                        + "         content, created_at, sender_id, read_flag,"
                        + "         ROW_NUMBER() OVER (PARTITION BY CASE WHEN sender_id = ? THEN receiver_id ELSE sender_id END"
                        + "                            ORDER BY created_at DESC, id DESC) AS rn"
                        + "  FROM direct_message WHERE scene_id = ? AND (sender_id = ? OR receiver_id = ?)"
                        + "), last_msg AS (SELECT * FROM pair WHERE rn = 1),"
                        + " unread AS ("
                        + "  SELECT sender_id AS peer_id, count(*) AS cnt FROM direct_message"
                        + "  WHERE scene_id = ? AND receiver_id = ? AND read_flag = 0 GROUP BY sender_id"
                        + ")"
                        + " SELECT l.peer_id, l.content, l.created_at, l.sender_id,"
                        + "        COALESCE(n.cnt, 0) AS unread"
                        + " FROM last_msg l LEFT JOIN unread n ON n.peer_id = l.peer_id"
                        + " ORDER BY l.created_at DESC",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    long peerId = rs.getLong("peer_id");
                    m.put("peerId", peerId);
                    m.put("lastContent", rs.getString("content"));
                    m.put("lastFromMe", rs.getLong("sender_id") == selfId);
                    m.put("lastAt", rs.getTimestamp("created_at").toLocalDateTime().toString().replace('T', ' '));
                    m.put("unread", rs.getInt("unread"));
                    return m;
                },
                selfId, selfId, sceneId, selfId, selfId, sceneId, selfId);
    }

    /** 把 peer → 我的未读标记为已读。 */
    public int markRead(String sceneId, long selfId, long peerId) {
        return jdbc.update(
                "UPDATE direct_message SET read_flag = 1 "
                        + "WHERE scene_id = ? AND receiver_id = ? AND sender_id = ? AND read_flag = 0",
                sceneId, selfId, peerId);
    }

    /** 我的总未读数（前端角标）。 */
    public int unreadTotal(String sceneId, long selfId) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM direct_message WHERE scene_id = ? AND receiver_id = ? AND read_flag = 0",
                Integer.class, sceneId, selfId);
        return n == null ? 0 : n;
    }

    /** 会话列表里对端的显示名：取最近一次出现过的名字。 */
    public String peerName(String sceneId, long peerId) {
        List<String> names = jdbc.queryForList(
                "SELECT COALESCE(sender_name, receiver_name) FROM direct_message "
                        + "WHERE scene_id = ? AND (sender_id = ? OR receiver_id = ?) "
                        + "ORDER BY created_at DESC LIMIT 1",
                String.class, sceneId, peerId, peerId);
        return names.isEmpty() ? null : names.get(0);
    }
}
