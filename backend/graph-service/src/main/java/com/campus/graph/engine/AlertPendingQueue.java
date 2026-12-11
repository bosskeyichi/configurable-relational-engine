package com.campus.graph.engine;

import java.util.List;

/**
 * 告警 pending 队列（回放 {@code bindAlertStore} 的落点）。
 *
 * <h3>为什么是接口而不是直接写 warning_event</h3>
 * {@code warning_event} 属 realtime-service（ADR-07 写者边界）。graph-service 直接跨库写它，
 * 就等于"图服务写实时库"成为一条绕过边界的链路——这类越界一开始只是一次 INSERT，
 * 之后会有第二处、第三处，最后没人说得清告警是谁写的。
 *
 * <p>因此本服务只<b>入队</b>，队列的消费方（把 pending 转成真正的告警）归 realtime-service。
 * 设计文档 K26-02 已记「本次只入队不消费」，本次沿用该口径。
 *
 * <h3>为什么入队要返回结果而不是 void</h3>
 * 调用方（回放接口）需要把"入队了几条、哪些失败了"回给运维。void 只能靠日志，
 * 而运维看的是接口返回。
 */
public interface AlertPendingQueue {

    /**
     * 入队一个待复核主体。
     *
     * @param subjectType 主体类型，如 {@code TASK} / {@code COURIER}
     * @param subjectId   主体业务 id
     * @param source      入队来源标识（回放接口固定 {@code replay}），便于消费方区分来源
     * @return true 表示本次确实入队；false 表示重复（同主体同来源已存在）
     */
    boolean enqueue(String subjectType, String subjectId, String source);

    /** 当前队列快照，供接口返回与测试断言。 */
    List<Entry> snapshot();

    /** 队列项。 */
    record Entry(String subjectType, String subjectId, String source, long enqueuedAt) {
    }
}
