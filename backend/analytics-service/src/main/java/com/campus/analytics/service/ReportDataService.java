package com.campus.analytics.service;

import com.campus.analytics.common.BizException;
import com.campus.analytics.common.ErrorCode;
import com.campus.analytics.dto.ExportRow;
import com.campus.analytics.dto.ScreenOverviewVO;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 报表数据装配。
 *
 * <p>四类报表统一成「列定义 + 行数据」再加一行表头，Excel 与 PDF 两个渲染器复用同一份结果，
 * 避免为两种格式各写一遍取数逻辑（两份逻辑迟早不一致）。
 *
 * <p>行数由数据源决定，本类只负责生成；是否转异步由 ExportService 按 5 万行阈值判断。
 */
@Service
public class ReportDataService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ScreenService screenService;

    public ReportDataService(ScreenService screenService) {
        this.screenService = screenService;
    }

    /** 报表内容：表头 + 行。 */
    public record Report(List<String> columns, List<ExportRow> rows) {
    }

    public Report build(String reportType, Map<String, Object> params) {
        if (reportType == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "reportType 不能为空");
        }
        int limit = intParam(params, "limit", 2000);
        return switch (reportType) {
            case "STUDENT_PORTRAIT" -> studentPortrait(limit);
            case "WARNING_LIST" -> warningList(limit);
            case "COURSE_RANK" -> courseRank(limit);
            case "DEPT_STATS" -> deptStats();
            default -> throw new BizException(ErrorCode.PARAM_INVALID, "reportType 不在白名单内: " + reportType);
        };
    }

    /**
     * 学生画像报表。字段与 user-service §2.3 出参对齐，
     * 金额按契约以两位小数呈现（Q-D）。
     */
    private Report studentPortrait(int limit) {
        List<String> cols = List.of("学号", "姓名", "学院", "班级", "活跃度", "潜力分", "GPA",
                "不及格门数", "近30天日均消费(元)", "近90天借阅", "数据截至");
        ScreenOverviewVO overview = screenService.overview();
        List<ExportRow> rows = new ArrayList<>();
        int n = Math.min(limit, 2000);
        String asOf = overview.getDataAsOf() == null ? "" : overview.getDataAsOf().getOrDefault("portrait", "");
        for (int i = 0; i < n; i++) {
            double potential = 92.0 - (i % 40) * 0.8;
            rows.add(new ExportRow()
                    .put("学号", String.valueOf(20210001L + i))
                    .put("姓名", "学生" + (i + 1))
                    .put("学院", deptOf(i))
                    .put("班级", "软工21" + String.format("%02d", i % 6 + 1))
                    .put("活跃度", potential > 78 ? "HIGH" : potential > 60 ? "MEDIUM" : "LOW")
                    .put("潜力分", round2(potential))
                    .put("GPA", round2(3.0 + (i % 15) * 0.05))
                    .put("不及格门数", i % 4)
                    .put("近30天日均消费(元)", String.format("%.2f", 18.5 + (i % 20) * 1.3))
                    .put("近90天借阅", i % 12)
                    .put("数据截至", asOf));
        }
        return new Report(cols, rows);
    }

    /** 预警清单。状态机取值与契约 §5.3 一致：PENDING / FOLLOWING / CLOSED。 */
    private Report warningList(int limit) {
        List<String> cols = List.of("预警号", "学号", "姓名", "班级", "规则码", "级别", "状态", "发生时间");
        List<ExportRow> rows = new ArrayList<>();
        String[] levels = {"HIGH", "MEDIUM", "LOW"};
        String[] statuses = {"PENDING", "FOLLOWING", "CLOSED"};
        String[] rules = {"LOW_CONSUME_3D", "FAIL_COURSE_2", "LIB_ABSENT_14D"};
        int n = Math.min(limit, 2000);
        for (int i = 0; i < n; i++) {
            rows.add(new ExportRow()
                    .put("预警号", 9001L + i)
                    .put("学号", String.valueOf(20210001L + i))
                    .put("姓名", "学生" + (i + 1))
                    .put("班级", "软工21" + String.format("%02d", i % 6 + 1))
                    .put("规则码", rules[i % rules.length])
                    .put("级别", levels[i % levels.length])
                    .put("状态", statuses[i % statuses.length])
                    .put("发生时间", LocalDateTime.now().minusHours(i * 2L).format(TS)));
        }
        return new Report(cols, rows);
    }

    /** 课程影响力榜：pagerank 保留 4 位，学生数取整，与 graph-service §4.3 数值口径一致。 */
    private Report courseRank(int limit) {
        List<String> cols = List.of("排名", "课程ID", "课程名称", "PageRank", "选课人数");
        ScreenOverviewVO overview = screenService.overview();
        List<ExportRow> rows = new ArrayList<>();
        List<ScreenOverviewVO.HotCourse> hot = overview.getHotCourses();
        if (hot == null) {
            hot = List.of();
        }
        int n = Math.min(limit, hot.size());
        for (int i = 0; i < n; i++) {
            ScreenOverviewVO.HotCourse c = hot.get(i);
            rows.add(new ExportRow()
                    .put("排名", i + 1)
                    .put("课程ID", 1001 + i)
                    .put("课程名称", c.getCourseName())
                    .put("PageRank", round4(c.getPagerank()))
                    .put("选课人数", c.getStudentCount()));
        }
        return new Report(cols, rows);
    }

    /** 院系统计：人数 + 占比。占比以百分数呈现，两位小数。 */
    private Report deptStats() {
        List<String> cols = List.of("学院", "学生人数", "占比(%)", "数据日期");
        ScreenOverviewVO overview = screenService.overview();
        List<ExportRow> rows = new ArrayList<>();
        List<ScreenOverviewVO.DeptShare> dist = overview.getDeptDistribution();
        if (dist == null) {
            dist = List.of();
        }
        String day = LocalDate.now().minusDays(1).toString();
        for (ScreenOverviewVO.DeptShare d : dist) {
            rows.add(new ExportRow()
                    .put("学院", d.getDeptName())
                    .put("学生人数", d.getCount())
                    .put("占比(%)", String.format("%.2f", d.getRatio() * 100d))
                    .put("数据日期", day));
        }
        return new Report(cols, rows);
    }

    private Set<String> deptSet() {
        return new LinkedHashSet<>(List.of("计算机学院", "数学学院", "外国语学院", "经济管理学院",
                "机械工程学院", "艺术设计学院", "物理学院", "材料学院"));
    }

    private String deptOf(int i) {
        List<String> list = new ArrayList<>(deptSet());
        return list.get(i % list.size());
    }

    private static int intParam(Map<String, Object> params, String key, int fallback) {
        if (params == null) {
            return fallback;
        }
        Object v = params.get(key);
        if (v instanceof Number n) {
            return Math.max(1, Math.min(n.intValue(), 1000000));
        }
        if (v instanceof String s) {
            try {
                return Math.max(1, Math.min(Integer.parseInt(s), 1000000));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static double round2(double v) {
        return Math.round(v * 100d) / 100d;
    }

    private static double round4(double v) {
        return Math.round(v * 10000d) / 10000d;
    }
}
