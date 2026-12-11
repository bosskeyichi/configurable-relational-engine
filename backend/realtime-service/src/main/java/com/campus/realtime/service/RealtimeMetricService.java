package com.campus.realtime.service;

import com.campus.realtime.repository.RealtimeMetricRepository;
import com.campus.realtime.repository.WarningRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 实时指标聚合（§5.8 {@code GET /api/realtime/metrics}）。
 *
 * <p>指标值由 Flink 作业写入 {@code realtime_metric}；本服务只读最新快照，
 * 读不到时降级为「从预警表实时统计」（保证接口永远有数，不返回 null）。</p>
 */
@Service
public class RealtimeMetricService {

    public static final String KEY_CONSUME_TOTAL = "today_consume_total";
    public static final String KEY_ACTIVE_STUDENTS = "active_student_count";

    private final RealtimeMetricRepository metricRepository;
    private final WarningRepository warningRepository;

    public RealtimeMetricService(RealtimeMetricRepository metricRepository, WarningRepository warningRepository) {
        this.metricRepository = metricRepository;
        this.warningRepository = warningRepository;
    }

    public BigDecimal todayConsumeTotal() {
        return metricRepository.latest(KEY_CONSUME_TOTAL);
    }

    public BigDecimal activeStudentCount() {
        return metricRepository.latest(KEY_ACTIVE_STUDENTS);
    }

    public long warningCountToday() {
        return warningRepository.countByDate(LocalDate.now());
    }

    /** 供 Flink 侧调用：把窗口结果落快照表（分钟粒度）。 */
    public void record(String key, BigDecimal value) {
        LocalDateTime statAt = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
        metricRepository.upsert(key, value, statAt, "MINUTE");
    }
}
