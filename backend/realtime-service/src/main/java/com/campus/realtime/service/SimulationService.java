package com.campus.realtime.service;

import com.campus.realtime.core.model.DailyConsume;
import com.campus.realtime.domain.WarningEventRow;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 演示用模拟器：不依赖 Kafka/Flink，直接喂 3 天消费数据触发判定。
 *
 * <p>用途：现场演示若 Flink 集群未启动，可用 {@code POST /api/realtime/dev/simulate}
 * 一键演示「连续 3 天低消费 → 预警落库 → 事件发出」的完整链路，且<b>复用同一套判定逻辑</b>，
 * 不会出现「演示口径与生产口径不一致」的问题。</p>
 */
@Service
public class SimulationService {

    private final WarningService warningService;

    public SimulationService(WarningService warningService) {
        this.warningService = warningService;
    }

    /** 批量灌入某学生最近 N 天的日消费，然后判定。 */
    public Optional<WarningEventRow> simulate(long studentId, String studentName, Long classId,
                                              List<String> amounts, LocalDate bizDate) {
        Map<LocalDate, DailyConsume> m = new HashMap<>();
        int days = amounts.size();
        for (int i = 0; i < days; i++) {
            LocalDate d = bizDate.minusDays(days - i);
            m.put(d, new DailyConsume(studentId, d, new BigDecimal(amounts.get(i)), 1));
        }
        return warningService.evaluateStudent(studentId, studentName, classId, bizDate, m);
    }

    /** 默认演示参数：2026-11-20~22 三天 8.50 / 6.00 / 0.00 元（与 API 契约 §5.1 示例一致）。 */
    public Optional<WarningEventRow> simulateDefault(long studentId, String studentName, Long classId) {
        return simulate(studentId, studentName, classId, List.of("8.50", "6.00", "0.00"), LocalDate.now());
    }

    public LocalDateTime now() {
        return LocalDateTime.now();
    }
}
