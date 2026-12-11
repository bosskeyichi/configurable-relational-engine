package com.campus.notify.dao;

import com.campus.notify.domain.NoticeTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 消息模板持久化（campus_notify.notice_template）。 */
@Repository
public class NoticeTemplateDao {

    private static final RowMapper<NoticeTemplate> MAPPER = (rs, i) -> {
        NoticeTemplate t = new NoticeTemplate();
        t.setTemplateCode(rs.getString("template_code"));
        t.setTitle(rs.getString("title_template"));
        t.setContent(rs.getString("content_template"));
        String channels = rs.getString("channels");
        t.setChannels(channels == null || channels.isBlank()
                ? new ArrayList<>() : new ArrayList<>(Arrays.asList(channels.split(","))));
        t.setSource(rs.getString("source"));
        Timestamp ts = rs.getTimestamp("updated_at");
        t.setUpdatedAt(ts == null ? null : ts.toLocalDateTime());
        return t;
    };

    private final JdbcTemplate jdbc;

    public NoticeTemplateDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<NoticeTemplate> listAll() {
        return jdbc.query("SELECT * FROM notice_template ORDER BY template_code", MAPPER);
    }

    public NoticeTemplate findByCode(String templateCode) {
        List<NoticeTemplate> list = jdbc.query(
                "SELECT * FROM notice_template WHERE template_code = ?", MAPPER, templateCode);
        return list.isEmpty() ? null : list.get(0);
    }

    /** 覆盖写模板；Nacos 推送失败时仍能落到 DB，保证下次启动可用 */
    public void upsert(NoticeTemplate t) {
        NoticeTemplate existing = findByCode(t.getTemplateCode());
        String channels = String.join(",", t.getChannels());
        Timestamp now = Timestamp.valueOf(java.time.LocalDateTime.now());
        if (existing == null) {
            jdbc.update("INSERT INTO notice_template "
                            + "(template_code, title_template, content_template, channels, source, updated_at) "
                            + "VALUES (?,?,?,?,?,?)",
                    t.getTemplateCode(), t.getTitle(), t.getContent(), channels,
                    t.getSource() == null ? "DB" : t.getSource(), now);
        } else {
            jdbc.update("UPDATE notice_template SET title_template = ?, content_template = ?, "
                            + "channels = ?, source = ?, updated_at = ? WHERE template_code = ?",
                    t.getTitle(), t.getContent(), channels,
                    t.getSource() == null ? "DB" : t.getSource(), now, t.getTemplateCode());
        }
    }
}
