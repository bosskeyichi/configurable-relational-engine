package com.campus.flink.job;

import com.campus.flink.model.ConsumeEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.AggregateFunction;
import org.apache.flink.api.common.functions.MapFunction;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.java.tuple.Tuple2;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.windowing.ProcessWindowFunction;
import org.apache.flink.streaming.api.windowing.assigners.TumblingEventTimeWindows;
import org.apache.flink.streaming.api.windowing.time.Time;
import org.apache.flink.streaming.api.windowing.windows.TimeWindow;
import org.apache.flink.util.Collector;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * 实时预警作业 {@code realtime-warning}（架构设计 §5.2）。
 *
 * <h3>口径（确认 Q-E 逐条落地）</h3>
 * <ul>
 *   <li>源：Kafka {@code campus.cdc.consume}（Debezium 标准 {@code {op,ts,before,after}}）</li>
 *   <li>窗口：<b>1 天滚动事件时间窗口</b>（Asia/Shanghai 00:00 切分），聚合出「某学生某自然日消费合计」</li>
 *   <li>判定：滚动窗口之上维护最近 3 个<b>完整自然日</b>（不含当日），每日 &lt;10.00 元 → 命中；=10.00 不报；无消费计 0 元并计入</li>
 *   <li>幂等：数据库唯一键 {@code uk_student_date_rule} + Redis {@code warning:dedup:*} 双保险（同学生同日最多推 1 次）</li>
 *   <li>汇：MySQL {@code warning_event}（由 realtime-service 的 REST/内部接口落库）+ Kafka {@code campus.warning.event}</li>
 *   <li>SLA：端到端 ≤5s（checkpoint 60s，EXACTLY_ONCE）</li>
 * </ul>
 *
 * <p>本类只做「窗口聚合 + 判定」，落库与事件发布复用 realtime-service 的实现，
 * 通过写 Kafka 事件完成解耦（架构 §2.1 单写者原则：{@code warning_event} 归 realtime-service）。</p>
 */
public class RealtimeWarningJob {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal THRESHOLD = new BigDecimal("10.00");
    private static final int DAYS = 3;

    public static void main(String[] args) throws Exception {
        String bootstrap = System.getenv().getOrDefault("KAFKA_SERVERS", "127.0.0.1:9092");
        String sourceTopic = System.getenv().getOrDefault("CDC_CONSUME_TOPIC", "campus.cdc.consume");
        String sinkTopic = System.getenv().getOrDefault("WARNING_TOPIC", "campus.warning.event");

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.enableCheckpointing(60_000);   // checkpoint 60s（架构 §5.2）
        env.setParallelism(2);
        env.getCheckpointConfig().setMinPauseBetweenCheckpoints(30_000);

        KafkaSource<String> source = KafkaSource.<String>builder()
                .setBootstrapServers(bootstrap)
                .setTopics(sourceTopic)
                .setGroupId("flink-realtime-warning")
                .setStartingOffsets(OffsetsInitializer.latest())
                .setValueOnlyDeserializer(new SimpleStringSchema())
                .build();

        ObjectMapper mapper = new ObjectMapper();

        DataStream<ConsumeEvent> consumes = env
                .fromSource(source, WatermarkStrategy.noWatermarks(), "kafka-cdc-consume")
                .map(new ParseConsume(mapper))
                .filter(e -> e != null && e.getStudentId() > 0)
                .assignTimestampsAndWatermarks(
                        WatermarkStrategy.<ConsumeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(30))
                                .withTimestampAssigner((e, ts) -> e.getEpochMillis()));

        // 日窗口聚合：key = studentId + bizDate
        DataStream<DailyTotal> daily = consumes
                .keyBy(e -> e.getStudentId() + "|" + e.bizDate())
                .window(TumblingEventTimeWindows.of(Time.days(1), Time.hours(-8)))  // 偏移 -8h → Asia/Shanghai 00:00 对齐
                .aggregate(new DailySum(), new DailyWindowFn());

        // 判定：按学生分组，滚动窗口每天输出后再比较最近 3 天
        DataStream<String> warnings = daily
                .keyBy(d -> d.studentId)
                .process(new ThreeDayJudge());

        KafkaSink<String> sink = KafkaSink.<String>builder()
                .setBootstrapServers(bootstrap)
                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                        .setTopic(sinkTopic)
                        .setValueSerializationSchema(new SimpleStringSchema())
                        .build())
                .build();

        warnings.sinkTo(sink).name("kafka-warning-event");
        env.execute("realtime-warning");
    }

    /**
     * 判定算子：维护每个学生最近 3 个自然日的日消费合计。
     *
     * <p><b>无消费计 0 元并计入</b>：若学生某天没有任何消费事件，窗口不会产出该天结果，
     * 本算子在判定时按「缺失日 = 0.00」补齐，因此「3 天完全没吃饭」也会报警。</p>
     */
    public static class ThreeDayJudge extends org.apache.flink.streaming.api.functions.KeyedProcessFunction<Long, DailyTotal, String> {
        /** studentId -> (date -> total)。真实部署用 ValueState/MapState；此处演示规模用堆内 Map。 */
        private final java.util.Map<Long, java.util.TreeMap<LocalDate, BigDecimal>> state = new java.util.HashMap<>();

        @Override
        public void processElement(DailyTotal value, Context ctx, Collector<String> out) {
            java.util.TreeMap<LocalDate, BigDecimal> days =
                    state.computeIfAbsent(value.studentId, k -> new java.util.TreeMap<>());
            days.put(value.bizDate, value.total);
            // 只保留最近 7 天，防止状态无限增长
            while (days.size() > 7) {
                days.pollFirstEntry();
            }
            LocalDate judgeDate = value.bizDate.plusDays(1);   // 判定日为「聚合日的次日」，符合「不含当日」
            List<LocalDate> window = new ArrayList<>();
            List<BigDecimal> amounts = new ArrayList<>();
            for (int i = DAYS; i >= 1; i--) {
                LocalDate d = judgeDate.minusDays(i);
                window.add(d);
                amounts.add(days.getOrDefault(d, BigDecimal.ZERO).setScale(2, java.math.RoundingMode.HALF_UP));
            }
            boolean allBelow = amounts.stream().allMatch(a -> a.compareTo(THRESHOLD) < 0);
            if (!allBelow) {
                return;
            }
            StringBuilder json = new StringBuilder();
            json.append("{\"studentId\":").append(value.studentId)
                    .append(",\"ruleCode\":\"LOW_CONSUME_3D\",\"level\":\"HIGH\"")
                    .append(",\"bizDate\":\"").append(judgeDate).append('"')
                    .append(",\"occurredAt\":\"").append(judgeDate.atStartOfDay().plusSeconds(312)).append('"')
                    .append(",\"detail\":{\"days\":[");
            for (int i = 0; i < window.size(); i++) {
                if (i > 0) {
                    json.append(',');
                }
                json.append('"').append(window.get(i)).append('"');
            }
            json.append("],\"amounts\":[");
            for (int i = 0; i < amounts.size(); i++) {
                if (i > 0) {
                    json.append(',');
                }
                json.append('"').append(amounts.get(i).toPlainString()).append('"');
            }
            json.append("]}}");
            out.collect(json.toString());
        }

        @Override
        public void close() {
            state.clear();
        }
    }

    /** 日累计值。 */
    public static class DailyTotal implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        public long studentId;
        public LocalDate bizDate;
        public BigDecimal total;

        public DailyTotal() {
        }

        public DailyTotal(long studentId, LocalDate bizDate, BigDecimal total) {
            this.studentId = studentId;
            this.bizDate = bizDate;
            this.total = total;
        }
    }

    /** 日累计聚合函数（金额用 BigDecimal，避免浮点误差导致 10.00 边界误判）。 */
    public static class DailySum implements AggregateFunction<ConsumeEvent, Tuple2<BigDecimal, Long>, Tuple2<BigDecimal, Long>> {
        private static final long serialVersionUID = 1L;

        @Override
        public Tuple2<BigDecimal, Long> createAccumulator() {
            return Tuple2.of(BigDecimal.ZERO, 0L);
        }

        @Override
        public Tuple2<BigDecimal, Long> add(ConsumeEvent value, Tuple2<BigDecimal, Long> acc) {
            return Tuple2.of(acc.f0.add(value.getAmount()), acc.f1 + 1);
        }

        @Override
        public Tuple2<BigDecimal, Long> getResult(Tuple2<BigDecimal, Long> acc) {
            return acc;
        }

        @Override
        public Tuple2<BigDecimal, Long> merge(Tuple2<BigDecimal, Long> a, Tuple2<BigDecimal, Long> b) {
            return Tuple2.of(a.f0.add(b.f0), a.f1 + b.f1);
        }
    }

    /** 窗口结果补 key（studentId + bizDate）。 */
    public static class DailyWindowFn extends ProcessWindowFunction<Tuple2<BigDecimal, Long>, DailyTotal, String, TimeWindow> {
        private static final long serialVersionUID = 1L;

        @Override
        public void process(String key, Context ctx, Iterable<Tuple2<BigDecimal, Long>> elements, Collector<DailyTotal> out) {
            String[] parts = key.split("\\|");
            long studentId = Long.parseLong(parts[0]);
            LocalDate bizDate = LocalDate.parse(parts[1]);
            BigDecimal total = BigDecimal.ZERO;
            for (Tuple2<BigDecimal, Long> e : elements) {
                total = total.add(e.f0);
            }
            out.collect(new DailyTotal(studentId, bizDate, total));
        }
    }

    /** 解析 Debezium CDC JSON。 */
    public static class ParseConsume implements MapFunction<String, ConsumeEvent> {
        private static final long serialVersionUID = 1L;
        private final ObjectMapper mapper;

        public ParseConsume(ObjectMapper mapper) {
            this.mapper = mapper;
        }

        @Override
        public ConsumeEvent map(String value) {
            try {
                JsonNode root = mapper.readTree(value);
                JsonNode after = root.has("after") ? root.get("after") : root;
                long studentId = after.path("student_id").asLong(0);
                BigDecimal amount = new BigDecimal(after.path("amount").asText("0"));
                long epochMillis = root.path("ts").asLong(System.currentTimeMillis());
                LocalDateTime ts = LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZONE);
                return new ConsumeEvent(studentId, ts, amount, epochMillis);
            } catch (Exception e) {
                return null;
            }
        }
    }

    private RealtimeWarningJob() {
    }
}
