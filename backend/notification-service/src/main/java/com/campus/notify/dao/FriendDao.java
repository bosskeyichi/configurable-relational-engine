package com.campus.notify.dao;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 好友关系读写。
 *
 * <p>三场景隔离靠 {@code scene_id} 列，与 direct_message 同一口径：企业员工的好友
 * 列表里不该出现校园学生。查询一律带 scene_id，不做跨场景聚合。
 *
 * <p>双向各存一行（A→B 与 B→A）。好处是「我的好友」只按 user_id 走索引；
 * 代价是加/删要写两行——放在同一事务里，不会出现只加了一半的状态。
 */
@Repository
public class FriendDao {

    private final JdbcTemplate jdbc;

    public FriendDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 好友 id 列表（不含名称，名称由调用方补齐或再查一次）。 */
    public List<Long> friendIds(String sceneId, long userId) {
        return jdbc.queryForList(
                "SELECT friend_id FROM friend_relation WHERE scene_id = ? AND user_id = ? ORDER BY created_at DESC",
                Long.class, sceneId, userId);
    }

    /** 是否存在好友关系。 */
    public boolean exists(String sceneId, long userId, long friendId) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM friend_relation WHERE scene_id = ? AND user_id = ? AND friend_id = ?",
                Integer.class, sceneId, userId, friendId);
        return n != null && n > 0;
    }

    /**
     * 加好友（双向）。
     *
     * <p>幂等：ON CONFLICT DO NOTHING —— 重复点击「加好友」不该报错，
     * 那是一次无效操作而不是异常。
     */
    public void add(String sceneId, long userId, long friendId) {
        String sql = "INSERT INTO friend_relation (scene_id, user_id, friend_id) VALUES (?, ?, ?) "
                + "ON CONFLICT (scene_id, user_id, friend_id) DO NOTHING";
        jdbc.update(sql, sceneId, userId, friendId);
        jdbc.update(sql, sceneId, friendId, userId);
    }

    /** 删好友（双向）。删不存在的行是空操作，不报错。 */
    public int remove(String sceneId, long userId, long friendId) {
        int a = jdbc.update("DELETE FROM friend_relation WHERE scene_id = ? AND user_id = ? AND friend_id = ?",
                sceneId, userId, friendId);
        int b = jdbc.update("DELETE FROM friend_relation WHERE scene_id = ? AND user_id = ? AND friend_id = ?",
                sceneId, friendId, userId);
        return Math.max(a, b);
    }

    /** 一次拿到「谁是我的好友」，供消息页标注「可发消息」。 */
    public Map<Long, Boolean> friendIdSet(String sceneId, long userId) {
        Map<Long, Boolean> out = new LinkedHashMap<>();
        for (Long id : friendIds(sceneId, userId)) {
            out.put(id, Boolean.TRUE);
        }
        return out;
    }

    /** 供测试与诊断：某场景下的好友边数。 */
    public int countAll(String sceneId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM friend_relation WHERE scene_id = ?",
                Integer.class, sceneId);
        return n == null ? 0 : n;
    }

    /** 批量确认哪些 id 已是好友（搜索结果标注用）。 */
    public List<Long> filterFriends(String sceneId, long userId, List<Long> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return new ArrayList<>();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(candidates.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(sceneId);
        args.add(userId);
        args.addAll(candidates);
        return jdbc.queryForList(
                "SELECT friend_id FROM friend_relation WHERE scene_id = ? AND user_id = ? "
                        + "AND friend_id IN (" + placeholders + ")",
                Long.class, args.toArray());
    }
}
