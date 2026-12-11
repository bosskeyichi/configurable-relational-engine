package com.campus.common.constant;

/**
 * Kafka 主题清单（架构设计 §3.2，冻结）。
 */
public final class KafkaTopics {

    /** 站内信/邮件推送请求。 */
    public static final String NOTICE_SEND = "campus.notice.send";

    /** 用户行为埋点（至多一次，允许丢）。 */
    public static final String BEHAVIOR_LOG = "campus.behavior.log";

    /** 由 notification-service 消费后推 WebSocket 帧（ADR-18）。 */
    public static final String WS_PUSH = "campus.ws.push";

    /** 图数据增量同步事件（ADR-07，仅 graph-service 消费并写 Neo4j）。 */
    public static final String GRAPH_SYNC = "campus.graph.sync";

    /** 预警事件（realtime-service 生产）。 */
    public static final String WARNING_EVENT = "campus.warning.event";

    private KafkaTopics() {
    }
}
