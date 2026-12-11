package com.campus.realtime.controller;

import com.campus.realtime.common.ApiResponse;
import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.domain.WarningEventRow;
import com.campus.realtime.core.model.LibGateWindow;
import com.campus.realtime.repository.LibGateRepository;
import com.campus.realtime.service.RankingService;
import com.campus.realtime.service.SimulationService;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 演示与自检接口（<b>仅 dev 剖面启用</b>，production 不注册）。
 *
 * <p>用途：现场演示 Flink/Kafka 未启动时，一键演示判定链路与排行榜写入，
 * 保证「可运行 + 可演示」；所有接口都会调用与生产<b>完全相同</b>的 {@code WarningService} 判定逻辑。</p>
 */
@RestController
@RequestMapping("/api/realtime/dev")
@Profile("dev")
public class DevController {

    private final SimulationService simulationService;
    private final RankingService rankingService;
    private final LibGateRepository libGateRepository;

    public DevController(SimulationService simulationService, RankingService rankingService,
                         LibGateRepository libGateRepository) {
        this.simulationService = simulationService;
        this.rankingService = rankingService;
        this.libGateRepository = libGateRepository;
    }

    /**
     * 灌入入馆小时窗口数据（演示 {@code GET /api/realtime/lib-gate}）。
     * 真实链路由 Flink {@code lib-gate-window} 作业 TUMBLE 1h 写入，本接口只为无 Flink 时演示。
     */
    @GetMapping("/libgate-seed")
    public ApiResponse<Map<String, Object>> libGateSeed(@RequestParam(name = "hours", defaultValue = "6") int hours) {
        if (hours < 1 || hours > 72) {
            throw new BizException(ErrorCode.PARAM_INVALID, "hours 取值范围 1–72");
        }
        java.time.LocalDateTime base = java.time.LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS);
        java.util.Random rnd = new java.util.Random(20260101);
        for (int i = hours - 1; i >= 0; i--) {
            java.time.LocalDateTime start = base.minusHours(i);
            libGateRepository.upsert(new LibGateWindow(start, start.plusHours(1), 80 + rnd.nextInt(160), java.time.LocalDateTime.now()));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("hours", hours);
        data.put("seeded", true);
        return ApiResponse.ok(data);
    }

    /**
     * 模拟一次「连续 3 天低消费」判定。
     * 入参示例：{@code {"studentId":20210001,"studentName":"张三","classId":301,"amounts":["8.50","6.00","0.00"]}}
     */
    @PostMapping("/simulate")
    public ApiResponse<Map<String, Object>> simulate(@RequestBody Map<String, Object> body) {
        long studentId = toLong(body.get("studentId"), 20210001L);
        String name = String.valueOf(body.getOrDefault("studentName", "张三"));
        Long classId = body.get("classId") == null ? 301L : toLong(body.get("classId"), 301L);
        @SuppressWarnings("unchecked")
        List<String> amounts = body.get("amounts") instanceof List
                ? (List<String>) body.get("amounts") : List.of("8.50", "6.00", "0.00");
        LocalDate bizDate = body.get("bizDate") == null ? LocalDate.now() : LocalDate.parse(String.valueOf(body.get("bizDate")));

        Optional<WarningEventRow> created = simulationService.simulate(studentId, name, classId, amounts, bizDate);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("hit", created.isPresent());
        created.ifPresent(r -> {
            data.put("warningId", r.getId());
            data.put("studentId", r.getStudentId());
            data.put("bizDate", r.getBizDate().toString());
            data.put("level", r.getLevel());
            data.put("status", r.getStatus());
            data.put("detailJson", r.getDetailJson());
        });
        if (created.isEmpty()) {
            data.put("reason", "未命中规则，或该学生今日已推送过（数据库唯一键 uk_student_date_rule 去重）");
        }
        return ApiResponse.ok(data);
    }

    /** 灌一条排行榜分值，便于演示 ZSET 排名（type=course|club）。 */
    @GetMapping("/rank-seed")
    public ApiResponse<Map<String, Object>> rankSeed(@RequestParam(name = "type") String type,
                                                     @RequestParam(name = "id") long id,
                                                     @RequestParam(name = "score", defaultValue = "1") int score) {
        rankingService.increment(type, id, "VIEW");
        for (int i = 1; i < score; i++) {
            rankingService.increment(type, id, "VIEW");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", type);
        data.put("id", id);
        data.put("score", score);
        return ApiResponse.ok(data);
    }

    private static long toLong(Object v, long dft) {
        try {
            return v == null ? dft : Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "参数必须为数字");
        }
    }
}
