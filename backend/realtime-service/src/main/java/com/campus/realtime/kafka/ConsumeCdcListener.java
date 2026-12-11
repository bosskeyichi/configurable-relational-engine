package com.campus.realtime.kafka;

import com.campus.realtime.core.model.DailyConsume;
import com.campus.realtime.service.WarningService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Kafka 消费侧（{@code campus.cdc.consume}，Debezium 标准 {@code {op, ts, before, after}} 格式）。
 *
 * <p>定位说明：生产链路里「日消费聚合」由 Flink 作业 {@code realtime-warning} 的 1 天滚动窗口完成
 * （见 services/flink-jobs）。本类是 <b>轻量等价实现</b>：仅用于容器内没有 Flink 集群时，
 * 让服务本身也能完成端到端演示（消费 CDC 事件 → 日聚合 → 判定 → 落库 → 发事件），
 * 两者共享同一份 {@link WarningService} 判定逻辑，口径完全一致。</p>
 *
 * <p>{@code campus.realtime.kafka-enabled=false}（lite 档默认）时不注册监听器，服务照常启动。</p>
 */
@Component
@ConditionalOnProperty(name = "campus.realtime.kafka-enabled", havingValue = "true")
public class ConsumeCdcListener {

    private static final Logger log = LoggerFactory.getLogger(ConsumeCdcListener.class);

    private final ObjectMapper mapper;
    private final WarningService warningService;
    /** studentId → (bizDate → 日累计)；真实部署由 Flink 状态后端承担，这里仅内存演示。 */
    private final Map<Long, Map<LocalDate, DailyConsume>> dailyState = new ConcurrentHashMap<>();

    public ConsumeCdcListener(ObjectMapper mapper, WarningService warningService) {
        this.mapper = mapper;
        this.warningService = warningService;
    }

    @KafkaListener(topics = "${campus.realtime.consume-topic:campus.cdc.consume}", groupId = "realtime-service")
    public void onConsume(String payload) {
        try {
            JsonNode root = mapper.readTree(payload);
            JsonNode after = root.has("after") ? root.get("after") : root;
            long studentId = after.path("student_id").asLong(after.path("studentId").asLong(0));
            if (studentId == 0) {
                return;
            }
            BigDecimal amount = new BigDecimal(after.path("amount").asText("0"));
            long epochMillis = root.path("ts").asLong(System.currentTimeMillis());
            LocalDateTime ts = LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.of("Asia/Shanghai"));

            Map<LocalDate, DailyConsume> byDay = dailyState.computeIfAbsent(studentId, k -> new ConcurrentHashMap<>());
            byDay.merge(ts.toLocalDate(),
                    new DailyConsume(studentId, ts.toLocalDate(), amount, 1),
                    (a, b) -> a.plus(amount, 1));

            // 每次消费事件后按「当日」复核一次；命中则按 bizDate 唯一键去重
            warningService.evaluateStudent(studentId, null, null, ts.toLocalDate(), byDay)
                    .ifPresent(w -> log.info("[Kafka 链路] 预警生成 warningId={} student={}", w.getId(), studentId));
        } catch (Exception e) {
            log.warn("CDC 消费解析失败（跳过该条）：{} payload={}", e.getMessage(), payload);
        }
    }
}
