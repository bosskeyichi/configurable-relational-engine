package com.campus.notify.service;

import com.campus.notify.dao.FriendDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 好友关系：搜索、添加、删除、列表。
 *
 * <h3>三场景隔离</h3>
 * 所有读写都带 {@code scene_id}。企业员工搜不到校园学生——这是硬隔离，
 * 不是靠前端隐藏。场景从网关注入的 {@code X-User-Scene} 取。
 *
 * <h3>管理员的特殊规则</h3>
 * 管理员不绑定场景，但「进入某个场景」时应能联系该场景的所有人（方便演示与运维）。
 * 这里不写表——动态把该场景全部账号当好友返回。写表的话，每加一个账号都要
 * 给所有管理员补关系，且账号删除后留下悬空关系。
 *
 * <h3>为什么加好友是双向的</h3>
 * 这是内部协作系统，不是社交产品，没有「关注/粉丝」的单向语义。
 * 单向会导致「我能给他发消息，他不能回」这种说不通的体验。
 */
@Service
public class FriendService {

    private static final Logger log = LoggerFactory.getLogger(FriendService.class);

    /** 管理员角色码：不绑定场景，进哪个场景就能联系该场景所有人。 */
    private static final String ROLE_ADMIN = "ADMIN";

    private final FriendDao friendDao;
    private final JdbcTemplate authJdbc;

    public FriendService(FriendDao friendDao,
                         @Qualifier("authDirectoryJdbcTemplate") JdbcTemplate authJdbc) {
        this.friendDao = friendDao;
        this.authJdbc = authJdbc;
    }

    /** 好友列表。管理员返回该场景全部账号。 */
    public List<Map<String, Object>> list(long userId, String roleCode) {
        String scene = currentScene();
        if (ROLE_ADMIN.equalsIgnoreCase(roleCode)) {
            return queryUsers(scene, null, userId);
        }
        List<Long> ids = friendDao.friendIds(scene, userId);
        if (ids.isEmpty()) {
            return List.of();
        }
        return queryUsersByIds(ids);
    }

    /**
     * 搜索本场景可加好友的人。
     *
     * @param keyword 账号或姓名，支持部分匹配；空串返回该场景前 20 人（方便「加点谁」）
     */
    public List<Map<String, Object>> search(long userId, String keyword) {
        String scene = currentScene();
        String kw = keyword == null ? "" : keyword.trim();
        List<Map<String, Object>> users = queryUsers(scene, kw.isEmpty() ? null : kw, userId);
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> u : users) {
            ids.add(((Number) u.get("userId")).longValue());
        }
        List<Long> already = friendDao.filterFriends(scene, userId, ids);
        for (Map<String, Object> u : users) {
            u.put("isFriend", already.contains(((Number) u.get("userId")).longValue()));
        }
        return users;
    }

    /** 加好友。双向写入，幂等。 */
    public Map<String, Object> add(long userId, long friendId) {
        String scene = currentScene();
        if (userId == friendId) {
            throw new IllegalArgumentException("不能加自己为好友");
        }
        // 目标必须存在且属于当前场景：否则「加好友」会变成一个可以探测
        // 其它场景账号是否存在的接口
        Integer exists = authJdbc.queryForObject(
                "SELECT count(*) FROM sys_user WHERE id = ? AND scene_id = ? AND status = 1 AND is_deleted = 0",
                Integer.class, friendId, scene);
        if (exists == null || exists == 0) {
            throw new IllegalArgumentException("该用户不在当前场景，无法添加");
        }
        friendDao.add(scene, userId, friendId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("friendId", friendId);
        out.put("added", true);
        return out;
    }

    /** 删好友。删不存在的返回 removed=false，不报错。 */
    public Map<String, Object> remove(long userId, long friendId) {
        String scene = currentScene();
        int n = friendDao.remove(scene, userId, friendId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("friendId", friendId);
        out.put("removed", n > 0);
        return out;
    }

    /** 判断某人是否是我的好友（发消息前校验用）。 */
    public boolean isFriend(long userId, long friendId, String roleCode) {
        if (ROLE_ADMIN.equalsIgnoreCase(roleCode)) {
            return true;
        }
        return friendDao.exists(currentScene(), userId, friendId);
    }

    /**
     * 当前请求所属场景。
     *
     * <p>没有请求上下文时回落 campus：本服务的接口都带网关注入的场景头，
     * 走不到这条兜底；留着是为了定时任务等场景不抛 NPE。
     */
    private String currentScene() {
        try {
            var attrs = RequestContextHolder.getRequestAttributes();
            if (attrs instanceof ServletRequestAttributes s) {
                String v = s.getRequest().getHeader("X-User-Scene");
                if (v != null && !v.isBlank()) {
                    return v.trim().toLowerCase(java.util.Locale.ROOT);
                }
            }
        } catch (Throwable ignored) {
            // 无 web 上下文
        }
        return "campus";
    }

    /** 按场景查账号，可选关键词。 */
    private List<Map<String, Object>> queryUsers(String scene, String keyword, long excludeUserId) {
        StringBuilder sql = new StringBuilder(
                "SELECT id, account, name, role_code, scene_id FROM sys_user "
                        + "WHERE scene_id = ? AND status = 1 AND is_deleted = 0 AND id <> ?");
        List<Object> args = new ArrayList<>();
        args.add(scene);
        args.add(excludeUserId);
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (account ILIKE ? OR name ILIKE ?)");
            String like = "%" + keyword + "%";
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY id LIMIT 50");
        return mapUsers(sql.toString(), args.toArray());
    }

    /** 按 id 批量查账号（好友列表用）。 */
    private List<Map<String, Object>> queryUsersByIds(List<Long> ids) {
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        String sql = "SELECT id, account, name, role_code, scene_id FROM sys_user "
                + "WHERE id IN (" + placeholders + ") AND status = 1 AND is_deleted = 0 ORDER BY id";
        return mapUsers(sql, ids.toArray());
    }

    private List<Map<String, Object>> mapUsers(String sql, Object[] args) {
        try {
            return authJdbc.query(sql, (rs, i) -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("userId", rs.getLong("id"));
                m.put("account", rs.getString("account"));
                m.put("name", rs.getString("name"));
                m.put("roleCode", rs.getString("role_code"));
                m.put("sceneId", rs.getString("scene_id"));
                return m;
            }, args);
        } catch (Exception e) {
            // 账号库不可用时返回空而不是 500：好友列表是辅助功能，
            // 它挂了不应该让整个消息页打不开
            log.warn("查询账号目录失败：{}", e.getMessage());
            return List.of();
        }
    }
}
