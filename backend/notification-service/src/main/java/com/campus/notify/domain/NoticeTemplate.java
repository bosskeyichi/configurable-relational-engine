package com.campus.notify.domain;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 消息模板，对应 campus_notify.notice_template（§8.2）。
 *
 * <p>source 区分 NACOS / DB：Nacos 是权威来源（改完即时生效、无需重启），
 * DB 只在 Nacos 拉不到时作为兜底，避免 Nacos 挂掉后完全发不出通知。
 */
public class NoticeTemplate {

    private String templateCode;
    private String title;
    private String content;
    private List<String> channels = new ArrayList<>();
    private String source;
    private LocalDateTime updatedAt;

    public String getTemplateCode() {
        return templateCode;
    }

    public void setTemplateCode(String templateCode) {
        this.templateCode = templateCode;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public List<String> getChannels() {
        return channels;
    }

    public void setChannels(List<String> channels) {
        this.channels = channels == null ? new ArrayList<>() : channels;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
