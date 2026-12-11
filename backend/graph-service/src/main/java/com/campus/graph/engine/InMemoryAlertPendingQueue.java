package com.campus.graph.engine;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 告警 pending 队列的进程内实现。
 *
 * <p>为什么先做进程内：消费方（realtime-service 把 pending 转成告警）还没实现。
 * 现在建一张跨库队列表，等于造一张只有写没有读的表——运维看到 pending 永远不减少，
 * 会误判成"回放入队坏了"。进程内队列如实表达"这一步到此为止"，
 * 重启即清空，不会被误认为持久化待办。
 *
 * <p>去重按 {@code (subjectType, subjectId, source)}：同一次回放里同一主体出现多次
 * （多条事件）只应入队一次，否则消费方会对同一个主体重复复核。
 */
@Component
public class InMemoryAlertPendingQueue implements AlertPendingQueue {

    private static final Logger log = LoggerFactory.getLogger(InMemoryAlertPendingQueue.class);

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    @Override
    public boolean enqueue(String subjectType, String subjectId, String source) {
        if (subjectType == null || subjectType.isBlank() || subjectId == null || subjectId.isBlank()) {
            // 主体不完整就不入队：入一条 ("","") 会让消费方无法定位任何东西，
            // 而队列里"看起来有一条"，比没有更难查
            log.warn("告警 pending 入队被跳过：主体不完整 type={} id={}", subjectType, subjectId);
            return false;
        }
        String key = subjectType + '|' + subjectId + '|' + source;
        Entry created = new Entry(subjectType, subjectId, source, System.currentTimeMillis());
        Entry previous = entries.putIfAbsent(key, created);
        if (previous != null) {
            return false;
        }
        log.info("告警 pending 入队 type={} id={} source={}", subjectType, subjectId, source);
        return true;
    }

    @Override
    public List<Entry> snapshot() {
        return new ArrayList<>(entries.values());
    }

    /** 清空，供测试与运维复位。 */
    public void clear() {
        entries.clear();
    }
}
