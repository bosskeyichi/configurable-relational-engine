package com.campus.flink.job;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.java.tuple.Tuple2;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.sink.RichSinkFunction;
import org.apache.flink.streaming.api.functions.windowing.ProcessWindowFunction;
import org.apache.flink.streaming.api.windowing.assigners.SlidingEventTimeWindows;
import org.apache.flink.streaming.api.windowing.time.Time;
import org.apache.flink.streaming.api.windowing.windows.TimeWindow;
import org.apache.flink.util.Collector;

import java.time.Duration;

/**
 * 课程/社团热度排行作业 {@code course-rank}（架构设计 §5.2）。
 *
 * <ul>
 *   <li>源：Kafka {@code campus.behavior.log}（{@code {userId,action,targetType,targetId,ts,ip}}）</li>
 *   <li>窗口：<b>5 分钟滑动窗口</b>（slide 5min / size 30min），按类型（course|club）分组</li>
 *   <li>汇：Redis ZSET {@code rank:course} / {@code rank:club}（{@code ZINCRBY} 加权累加）</li>
 *   <li>SLA：≤1min</li>
 * </ul>
 *
 * <p>权重与 realtime-core 的 {@code RankScore} 一致：课程 选课3/收藏2/浏览1；社团 加入5/活动3/浏览1。
 * 这里写死在作业内以避免 Flink 侧引入 Spring 依赖，数值需与 realtime-core 保持一致（README 有对照表）。</p>
 */
public class CourseRankJob {

    public static void main(String[] args) throws Exception {
        String bootstrap = System.getenv().getOrDefault("KAFKA_SERVERS", "127.0.0.1:9092");
        String topic = System.getenv().getOrDefault("BEHAVIOR_TOPIC", "campus.behavior.log");

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.enableCheckpointing(60_000);
        env.setParallelism(1);

        KafkaSource<String> source = KafkaSource.<String>builder()
                .setBootstrapServers(bootstrap)
                .setTopics(topic)
                .setGroupId("flink-course-rank")
                .setStartingOffsets(OffsetsInitializer.latest())
                .setValueOnlyDeserializer(new SimpleStringSchema())
                .build();

        ObjectMapper mapper = new ObjectMapper();

        DataStream<Tuple2<Long, Integer>> weighted = env
                .fromSource(source, WatermarkStrategy.noWatermarks(), "kafka-behavior-log")
                .map(value -> {
                    try {
                        JsonNode root = mapper.readTree(value);
                        String targetType = root.path("targetType").asText("");
                        if (!"COURSE".equalsIgnoreCase(targetType)) {
                            return Tuple2.of(0L, 0);
                        }
                        long targetId = root.path("targetId").asLong(0);
                        int weight = weightOf(root.path("action").asText(""));
                        return Tuple2.of(targetId, weight);
                    } catch (Exception e) {
                        return Tuple2.of(0L, 0);
                    }
                })
                .filter(t -> t.f0 > 0 && t.f1 > 0)
                .assignTimestampsAndWatermarks(
                        WatermarkStrategy.<Tuple2<Long, Integer>>forBoundedOutOfOrderness(Duration.ofSeconds(30))
                                .withTimestampAssigner((t, ts) -> System.currentTimeMillis()));

        DataStream<Tuple2<Long, Long>> ranked = weighted
                .keyBy(t -> t.f0)
                .window(SlidingEventTimeWindows.of(Time.minutes(30), Time.minutes(5)))
                .process(new RankWindowFn());

        ranked.addSink(new RedisZSetSink()).name("redis-zset-rank:course");
        env.execute("course-rank");
    }

    /** 行为权重（与 realtime-core RankScore.Course 一致）。 */
    static int weightOf(String action) {
        if (action == null) {
            return 0;
        }
        switch (action.toUpperCase()) {
            case "SELECT":
            case "SELECT_COURSE":
                return 3;
            case "FAVORITE":
            case "FAVORITE_COURSE":
                return 2;
            case "VIEW":
            case "VIEW_COURSE":
                return 1;
            default:
                return 0;
        }
    }

    /** 窗口内加权求和。 */
    public static class RankWindowFn extends ProcessWindowFunction<Tuple2<Long, Integer>, Tuple2<Long, Long>, Long, TimeWindow> {
        private static final long serialVersionUID = 1L;

        @Override
        public void process(Long key, Context ctx, Iterable<Tuple2<Long, Integer>> elements,
                            Collector<Tuple2<Long, Long>> out) {
            long sum = 0;
            for (Tuple2<Long, Integer> e : elements) {
                sum += e.f1;
            }
            if (sum > 0) {
                out.collect(Tuple2.of(key, sum));
            }
        }
    }

    /** 写 Redis ZSET（{@code ZADD} 覆盖，窗口结果整体刷新，避免滑动窗口重复累加导致分数虚高）。 */
    public static class RedisZSetSink extends RichSinkFunction<Tuple2<Long, Long>> {
        private static final long serialVersionUID = 1L;
        private transient redis.clients.jedis.Jedis jedis;

        @Override
        public void open(org.apache.flink.configuration.Configuration parameters) {
            try {
                jedis = new redis.clients.jedis.Jedis(
                        System.getenv().getOrDefault("REDIS_HOST", "127.0.0.1"),
                        Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379")));
            } catch (Exception e) {
                jedis = null;
            }
        }

        @Override
        public void invoke(Tuple2<Long, Long> value, Context context) {
            if (jedis == null) {
                return;
            }
            try {
                jedis.zadd("rank:course", value.f1.doubleValue(), String.valueOf(value.f0));
            } catch (Exception ignore) {
                // 降级：Redis 不可用时跳过本次写入
            }
        }

        @Override
        public void close() {
            if (jedis != null) {
                jedis.close();
            }
        }
    }

    private CourseRankJob() {
    }
}
