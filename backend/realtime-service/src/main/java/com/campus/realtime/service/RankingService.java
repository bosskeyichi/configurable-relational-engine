package com.campus.realtime.service;

import com.campus.realtime.core.model.RankScore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 实时排行榜（Redis ZSET {@code rank:course} / {@code rank:club}，db §13）。
 *
 * <p>写入路径：Flink {@code course-rank} 作业 5 分钟滑动窗口聚合后调用
 * {@link #increment(String, long, String)} 累加；读取路径：{@code GET /api/realtime/rank/{type}}
 * 用 {@code ZREVRANGE ... WITHSCORES} 取 Top N（P95 ≤500ms，确认 Q-A）。</p>
 *
 * <p><b>降级（架构 §10.4）</b>：Redis 不可用时自动切到进程内 {@link ConcurrentHashMap} 计数，
 * 接口照常返回真实排名（仅单实例有效），并在响应 {@code degraded} 标记中说明；
 * 恢复后 Redis 重新成为唯一真源。这样现场演示即使没起 Redis 也能演示排行榜。</p>
 */
@Service
public class RankingService {

    private static final Logger log = LoggerFactory.getLogger(RankingService.class);
    public static final String KEY_COURSE = "rank:course";
    public static final String KEY_CLUB = "rank:club";
    /** 上一周期快照，用于计算 trend（up/down/flat）。 */
    public static final String KEY_COURSE_PREV = "rank:course:prev";
    public static final String KEY_CLUB_PREV = "rank:club:prev";

    private final StringRedisTemplate redis;

    /** 降级容器：redis 不可用时按 key 记录 id -> score。 */
    private final Map<String, Map<Long, Double>> fallback = new ConcurrentHashMap<>();
    private final AtomicBoolean degraded = new AtomicBoolean(false);

    public RankingService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public static String keyOf(String type) {
        String t = type == null ? "course" : type.trim().toLowerCase();
        if ("course".equals(t)) {
            return KEY_COURSE;
        }
        if ("club".equals(t)) {
            return KEY_CLUB;
        }
        throw new IllegalArgumentException("type 仅支持 course|club");
    }

    /** 是否处于降级（内存）模式。 */
    public boolean isDegraded() {
        return degraded.get();
    }

    /** 行为加权累加（课程：选课 3 / 收藏 2 / 浏览 1；社团：加入 5 / 活动 3 / 浏览 1）。 */
    public void increment(String type, long id, String action) {
        String key = keyOf(type);
        int weight = "course".equalsIgnoreCase(type)
                ? RankScore.Course.weightOf(action)
                : RankScore.Club.weightOf(action);
        if (weight == 0) {
            return;
        }
        try {
            redis.opsForZSet().incrementScore(key, String.valueOf(id), weight);
            degraded.set(false);
        } catch (RuntimeException e) {
            markDegraded(key, id, weight);
        }
    }

    /** 绝对分值覆盖写（Flink 窗口结果整批刷新时使用，避免重复累加）。 */
    public void putAll(String type, Map<Long, Double> scores) {
        String key = keyOf(type);
        if (scores.isEmpty()) {
            return;
        }
        try {
            Set<ZSetOperations.TypedTuple<String>> tuples = new java.util.HashSet<>();
            scores.forEach((id, score) -> tuples.add(new DefaultTypedTuple<>(String.valueOf(id), score)));
            redis.opsForZSet().add(key, tuples);
            degraded.set(false);
        } catch (RuntimeException e) {
            Map<Long, Double> mem = fallback.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
            mem.putAll(scores);
            degraded.set(true);
            log.warn("排行榜批量写入降级为内存模式 key={} err={}", key, e.getMessage());
        }
    }

    /**
     * Top N 查询。
     *
     * @return 有序列表（rank 从 1 开始）；Redis 与内存都空时返回空列表
     */
    public List<Map<String, Object>> top(String type, int top) {
        String key = keyOf(type);
        List<Map.Entry<Long, Double>> entries = new ArrayList<>();
        try {
            Set<ZSetOperations.TypedTuple<String>> tuples = redis.opsForZSet().reverseRangeWithScores(key, 0, top - 1L);
            if (tuples != null) {
                for (ZSetOperations.TypedTuple<String> t : tuples) {
                    entries.add(Map.entry(Long.parseLong(t.getValue()),
                            t.getScore() == null ? 0D : t.getScore()));
                }
            }
            degraded.set(false);
        } catch (RuntimeException e) {
            log.warn("排行榜查询降级为内存模式 key={} err={}", key, e.getMessage());
            degraded.set(true);
        }
        if (entries.isEmpty()) {
            Map<Long, Double> mem = fallback.getOrDefault(key, Map.of());
            entries = mem.entrySet().stream()
                    .sorted(Map.Entry.<Long, Double>comparingByValue(Comparator.reverseOrder()))
                    .limit(top)
                    .toList();
        }
        List<Map<String, Object>> out = new ArrayList<>(entries.size());
        int rank = 1;
        for (Map.Entry<Long, Double> e : entries) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("rank", rank++);
            item.put("id", e.getKey());
            item.put("name", displayName(type, String.valueOf(e.getKey())));
            item.put("score", Math.round(e.getValue()));
            item.put("trend", trend(type, String.valueOf(e.getKey()), e.getValue()));
            out.add(item);
        }
        return out;
    }

    /** 名称展示：本服务不查主数据（边界 §2.2），返回带 ID 的占位名，由前端/网关聚合时补全。 */
    private String displayName(String type, String id) {
        return ("course".equalsIgnoreCase(type) ? "课程#" : "社团#") + id;
    }

    private String trend(String type, String id, double current) {
        String prevKey = "course".equalsIgnoreCase(type) ? KEY_COURSE_PREV : KEY_CLUB_PREV;
        try {
            Double prev = redis.opsForZSet().score(prevKey, id);
            if (prev == null) {
                return "flat";
            }
            if (current > prev) {
                return "up";
            }
            if (current < prev) {
                return "down";
            }
            return "flat";
        } catch (RuntimeException ignore) {
            return "flat";
        }
    }

    /** 每 5 分钟把当前榜复制为上一周期快照（trend 计算依据）。 */
    public void snapshot() {
        for (String[] pair : new String[][]{{KEY_COURSE, KEY_COURSE_PREV}, {KEY_CLUB, KEY_CLUB_PREV}}) {
            try {
                if (Boolean.TRUE.equals(redis.hasKey(pair[0]))) {
                    redis.delete(pair[1]);
                    redis.opsForZSet().unionAndStore(pair[0], List.of(), pair[1]);
                }
            } catch (RuntimeException e) {
                log.debug("排行榜快照跳过（Redis 不可用）key={}", pair[0]);
            }
        }
    }

    private void markDegraded(String key, long id, int weight) {
        Map<Long, Double> mem = fallback.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
        mem.merge(id, (double) weight, Double::sum);
        degraded.set(true);
    }

    public LocalDateTime dataAsOf() {
        return LocalDateTime.now();
    }
}
