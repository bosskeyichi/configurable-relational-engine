package com.campus.notify.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Kafka {@code campus.ws.push} 的消息体（架构 §3.2：{msgType, receiverIds[], payload}）。
 *
 * <p>同时承担 {@code campus.notice.send}（{templateCode, receiverIds, vars, channels}）
 * 的字段：两种事件的接收人字段同义，合成一个 DTO 可以少写一套反序列化配置；
 * 由消费者按 topic 决定走"直接推帧"还是"套模板生成站内信"。
 */
public class WsPushMessage {

    /** WARNING / NOTICE / SYSTEM */
    private String msgType;
    private List<Long> receiverIds = new ArrayList<>();
    private Map<String, Object> payload = new LinkedHashMap<>();

    /** 以下字段仅 campus.notice.send 使用 */
    private String templateCode;
    private Map<String, Object> vars = new LinkedHashMap<>();
    private List<String> channels = new ArrayList<>();

    public String getMsgType() {
        return msgType;
    }

    public void setMsgType(String msgType) {
        this.msgType = msgType;
    }

    public List<Long> getReceiverIds() {
        return receiverIds;
    }

    public void setReceiverIds(List<Long> receiverIds) {
        this.receiverIds = receiverIds == null ? new ArrayList<>() : receiverIds;
    }

    public Map<String, Object> getPayload() {
        return payload;
    }

    public void setPayload(Map<String, Object> payload) {
        this.payload = payload == null ? new LinkedHashMap<>() : payload;
    }

    public String getTemplateCode() {
        return templateCode;
    }

    public void setTemplateCode(String templateCode) {
        this.templateCode = templateCode;
    }

    public Map<String, Object> getVars() {
        return vars;
    }

    public void setVars(Map<String, Object> vars) {
        this.vars = vars == null ? new LinkedHashMap<>() : vars;
    }

    public List<String> getChannels() {
        return channels;
    }

    public void setChannels(List<String> channels) {
        this.channels = channels == null ? new ArrayList<>() : channels;
    }
}
