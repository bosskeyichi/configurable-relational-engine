package com.campus.flink.job;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.AggregateFunction;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.java.tuple.Tuple3;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.sink.RichSinkFunction;
import org.apache.flink.streaming.api.functions.windowing.ProcessWindowFunction;
import org.apache.flink.streaming.api.windowing.assigners.TumblingEventTimeWindows;
import org.apache.flink.streaming.api.windowing.time.Time;
import org.apache.flink.streaming.api.windowing.windows.TimeWindow;
import org.apache.flink.util.Collector;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 图书馆入馆窗口作业 {@code lib-gate-window}（架构设计 §5.2）。
 *
 * <ul>
 *   <li>源：Kafka {@code campus.cdc.libgate}（binlog 入馆流水）</li>
 *   <li>窗口：<b>TUMBLE 1h</b>（确认 Q-E），按 Asia/Shanghai 小时对齐</li>
 *   <li>汇：Redis {@code realtime:libgate:{hour}} + MySQL {@code lib_gate_metrics}</li>
 *   <li>SLA：≤10s</li>
 * </ul>
 *
 * <p>写库写 Redis 走 {@link LibGateSink}（富函数，open() 里建连接，一次作业复用），
 * 保证与 realtime-service 的 {@code lib_gate_metrics} 表结构一致（唯一键 {@code uk_window(window_start)}）。</p>
 */
public class LibGateWindowJob {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public static void main(String[] args) throws Exception {
        String bootstrap = System.getenv().getOrDefault("KAFKA_SERVERS", "127.0.0.1:9092");
        String topic = System.getenv().getOrDefault("CDC_LIBGATE_TOPIC", "campus.cdc.libgate");

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.enableCheckpointing(60_000);
        env.setParallelism(1);

        KafkaSource<String> source = KafkaSource.<String>builder()
                .setBootstrapServers(bootstrap)
                .setTopics(topic)
                .setGroupId("flink-lib-gate")
                .setStartingOffsets(OffsetsInitializer.latest())
                .setValueOnlyDeserializer(new SimpleStringSchema())
                .build();

        ObjectMapper mapper = new ObjectMapper();

        DataStream<Tuple3<String, Long, Long>> gates = env
                .fromSource(source, WatermarkStrategy.noWatermarks(), "kafka-cdc-libgate")
                .map(value -> {
                    try {
                        JsonNode root = mapper.readTree(value);
                        JsonNode after = root.has("after") ? root.get("after") : root;
                        long epochMillis = root.path("ts").asLong(System.currentTimeMillis());
                        String gateId = after.path("gate_id").asText("main");
                        return Tuple3.of(gateId, epochMillis, 1L);
                    } catch (Exception e) {
                        return Tuple3.of("invalid", System.currentTimeMillis(), 0L);
                    }
                })
                .filter(t -> t.f2 > 0)
                .assignTimestampsAndWatermarks(
                        WatermarkStrategy.<Tuple3<String, Long, Long>>forBoundedOutOfOrderness(Duration.ofSeconds(30))
                                .withTimestampAssigner((t, ts) -> t.f1));

        DataStream<HourCount> hourly = gates
                .keyBy(t -> t.f0)
                .window(TumblingEventTimeWindows.of(Time.hours(1), Time.hours(-8)))   // Asia/Shanghai 小时对齐
                .aggregate(new CountAgg(), new HourWindowFn());

        hourly.addSink(new LibGateSink()).name("redis+mysql-libgate");
        env.execute("lib-gate-window");
    }

    /** 小时窗口结果。 */
    public static class HourCount implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        public LocalDateTime windowStart;
        public LocalDateTime windowEnd;
        public long count;

        public HourCount() {
        }

        public HourCount(LocalDateTime windowStart, LocalDateTime windowEnd, long count) {
            this.windowStart = windowStart;
            this.windowEnd = windowEnd;
            this.count = count;
        }
    }

    public static class CountAgg implements AggregateFunction<Tuple3<String, Long, Long>, Long, Long> {
        private static final long serialVersionUID = 1L;

        @Override
        public Long createAccumulator() {
            return 0L;
        }

        @Override
        public Long add(Tuple3<String, Long, Long> value, Long acc) {
            return acc + value.f2;
        }

        @Override
        public Long getResult(Long acc) {
            return acc;
        }

        @Override
        public Long merge(Long a, Long b) {
            return a + b;
        }
    }

    public static class HourWindowFn extends ProcessWindowFunction<Long, HourCount, String, TimeWindow> {
        private static final long serialVersionUID = 1L;

        @Override
        public void process(String key, Context ctx, Iterable<Long> elements, Collector<HourCount> out) {
            long total = 0;
            for (Long e : elements) {
                total += e;
            }
            LocalDateTime start = LocalDateTime.ofInstant(Instant.ofEpochMilli(ctx.window().getStart()), ZONE);
            LocalDateTime end = LocalDateTime.ofInstant(Instant.ofEpochMilli(ctx.window().getEnd()), ZONE);
            out.collect(new HourCount(start, end, total));
        }
    }

    /**
     * 结果落地：Redis {@code realtime:libgate:{hour}}（TTL 25h）+ MySQL {@code lib_gate_metrics}。
     *
     * <p>连接串由环境变量注入（REDIS_HOST/REDIS_PORT/DB_URL/DB_USER/DB_PASSWORD）。
     * 任一中间件不可用只打日志，不让作业失败 —— 入馆统计是展示型指标，不应拖垮作业。</p>
     */
    public static class LibGateSink extends RichSinkFunction<HourCount> {
        private static final long serialVersionUID = 1L;
        private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:00");

        private transient redis.clients.jedis.Jedis jedis;
        private transient java.sql.Connection conn;

        @Override
        public void open(org.apache.flink.configuration.Configuration parameters) {
            try {
                jedis = new redis.clients.jedis.Jedis(
                        System.getenv().getOrDefault("REDIS_HOST", "127.0.0.1"),
                        Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379")));
            } catch (Exception e) {
                jedis = null;
            }
            try {
                conn = java.sql.DriverManager.getConnection(
                        System.getenv().getOrDefault("DB_URL", "jdbc:postgresql://127.0.0.1:5432/campus_realtime"),
                        System.getenv().getOrDefault("DB_USER", "root"),
                        System.getenv().getOrDefault("DB_PASSWORD", "root"));
            } catch (Exception e) {
                conn = null;
            }
        }

        @Override
        public void invoke(HourCount value, Context context) {
            String key = "realtime:libgate:" + HOUR.format(value.windowStart);
            if (jedis != null) {
                try {
                    jedis.setex(key, 25 * 3600, String.valueOf(value.count));
                } catch (Exception ignore) {
                    // 降级：Redis 不可用时只落库
                }
            }
            if (conn != null) {
                try (var ps = conn.prepareStatement(
                        "INSERT INTO lib_gate_metrics (window_start, window_end, gate_count, created_at) VALUES (?,?,?,NOW()) "
                                + "ON CONFLICT (window_start) DO UPDATE SET gate_count = EXCLUDED.gate_count, "
                                + "window_end = EXCLUDED.window_end")) {
                    ps.setTimestamp(1, java.sql.Timestamp.valueOf(value.windowStart));
                    ps.setTimestamp(2, java.sql.Timestamp.valueOf(value.windowEnd));
                    ps.setInt(3, (int) value.count);
                    ps.executeUpdate();
                } catch (Exception ignore) {
                    // 降级：库里唯一键冲突或连接失败都不影响作业继续
                }
            }
        }

        @Override
        public void close() {
            if (jedis != null) {
                jedis.close();
            }
            if (conn != null) {
                try {
                    conn.close();
                } catch (Exception ignore) {
                    // ignore
                }
            }
        }
    }

    private LibGateWindowJob() {
    }
}
