package com.campus.realtime;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * realtime-service 启动类（:8085）。
 *
 * <p>职责边界（架构 §2.2）：Flink 作业管理、消费预警判定、入馆窗口统计、Redis ZSET 排行榜、预警事件发布。
 * <b>不持有 WebSocket 连接</b>（ADR-18），只发 Kafka {@code campus.ws.push}。</p>
 */
@SpringBootApplication
@EnableScheduling
public class RealtimeApplication {

    public static void main(String[] args) {
        SpringApplication.run(RealtimeApplication.class, args);
    }
}
