package com.campus.notify.domain;

import java.time.LocalDateTime;

/**
 * 站内信，对应 campus_notify.notice_message（docs/数据库设计.md §8.1）。
 *
 * <p>同一条 msg_id 会按收件人拆成多行，(msg_id, receiver_id) 唯一键保证
 * Kafka 至少一次投递不会造成重复站内信。
 */
public class NoticeMessage {

    private Long id;
    private String msgId;
    private Long receiverId;
    /** WARNING / NOTICE / SYSTEM，契约 §7.1 的 msgType 枚举 */
    private String msgType;
    private String title;
    private String content;
    /** 业务主键，前端点开消息时用它跳转到具体业务页 */
    private Long bizId;
    private boolean read;
    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getMsgId() {
        return msgId;
    }

    public void setMsgId(String msgId) {
        this.msgId = msgId;
    }

    public Long getReceiverId() {
        return receiverId;
    }

    public void setReceiverId(Long receiverId) {
        this.receiverId = receiverId;
    }

    public String getMsgType() {
        return msgType;
    }

    public void setMsgType(String msgType) {
        this.msgType = msgType;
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

    public Long getBizId() {
        return bizId;
    }

    public void setBizId(Long bizId) {
        this.bizId = bizId;
    }

    public boolean isRead() {
        return read;
    }

    public void setRead(boolean read) {
        this.read = read;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
