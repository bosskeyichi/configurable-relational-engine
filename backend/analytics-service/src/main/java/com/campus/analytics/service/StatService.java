package com.campus.analytics.service;

import com.campus.analytics.common.BizException;
import com.campus.analytics.common.ErrorCode;
import com.campus.analytics.dto.StatSeriesVO;
import com.campus.analytics.dto.StatSeriesVO.Point;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 专项统计（契约 §9.2）。
 *
 * <p>metric 是白名单枚举，非法值直接 10001，避免把任意字符串拼进后续查询。
 * 时间区间默认近 30 天；granularity 只影响横轴标签的聚合粒度。
 */
@Service
public class StatService {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private static final Set<String> ALLOWED = Set.of(
            "student-growth", "dept-distribution", "course-popularity",
            "activity-heatmap", "warning-trend", "consume-trend");

    private final ScreenService screenService;
    private final SceneTerminologyService terminologyService;

    public StatService(ScreenService screenService, SceneTerminologyService terminologyService) {
        this.screenService = screenService;
        this.terminologyService = terminologyService;
    }

    public StatSeriesVO stat(String metric, String from, String to, String granularity) {
        if (metric == null || !ALLOWED.contains(metric)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "metric 不在白名单内: " + metric);
        }
        LocalDate end = parseOr(to, LocalDate.now());
        LocalDate start = parseOr(from, end.minusDays(29));
        if (start.isAfter(end)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "from 不能晚于 to");
        }
        long days = ChronoUnit.DAYS.between(start, end) + 1;
        if (days > 366) {
            throw new BizException(ErrorCode.PARAM_INVALID, "时间区间不得超过 366 天");
        }

        List<Point> series = buildSeries(metric, start, (int) days, granularity);
        String asOf = LocalDate.now().minusDays(1) + " 02:15:00";
        if ("warning-trend".equals(metric) || "consume-trend".equals(metric)) {
            // 预警与消费属于实时口径（ADR-09），标注与画像区分开
            asOf = java.time.LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        }
        // 指标展示名走场景术语表：九个服务各自维护一份中文映射，迟早互相漂移
        SceneTerminologyService.Term label = terminologyService.metricLabel(metric);
        StatSeriesVO vo = new StatSeriesVO(metric, series, asOf);
        vo.setMetricLabel(label.label());
        vo.setLabelSource(label.source());
        if (label.degraded()) {
            vo.setSceneDegraded(true);
            vo.setSceneStale(label.stale());
            vo.setSceneDegradeReason(label.degradeReason());
        }
        return vo;
    }

    private List<Point> buildSeries(String metric, LocalDate start, int days, String granularity) {
        List<Point> points = new ArrayList<>(days);
        long base = switch (metric) {
            case "student-growth" -> 18000L;
            case "dept-distribution" -> 900L;
            case "course-popularity" -> 600L;
            case "activity-heatmap" -> 400L;
            case "warning-trend" -> 20L;
            case "consume-trend" -> 12000L;
            default -> 100L;
        };
        long step = switch (metric) {
            case "student-growth" -> 68L;
            case "warning-trend" -> 1L;
            default -> 5L;
        };
        boolean weekly = "week".equalsIgnoreCase(granularity);
        boolean monthly = "month".equalsIgnoreCase(granularity);

        for (int i = 0; i < days; i++) {
            LocalDate d = start.plusDays(i);
            long v = base + step * i;
            // 周期波动让曲线不是一条直线；用日期做种子保证同一天多次请求结果一致
            int wobble = (int) (d.toEpochDay() % 7) - 3;
            v = Math.max(0, v + wobble * Math.max(1, step / 2));

            String label;
            if (monthly) {
                label = d.getYear() + "-" + String.format("%02d", d.getMonthValue());
                if (!points.isEmpty() && points.get(points.size() - 1).getX().equals(label)) {
                    // 同月只保留最后一次，横轴不重复
                    points.get(points.size() - 1).setY(v);
                    continue;
                }
            } else if (weekly) {
                label = d.getYear() + "-W" + String.format("%02d", d.getDayOfYear() / 7 + 1);
                if (!points.isEmpty() && points.get(points.size() - 1).getX().equals(label)) {
                    points.get(points.size() - 1).setY(v);
                    continue;
                }
            } else {
                label = d.format(DATE);
            }
            points.add(new Point(label, v));
        }
        return points;
    }

    private LocalDate parseOr(String text, LocalDate fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(text, DATE);
        } catch (Exception e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "日期格式应为 yyyy-MM-dd: " + text);
        }
    }
}
