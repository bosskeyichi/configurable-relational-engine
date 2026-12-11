package com.campus.analytics.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 指标异动归因（「为什么变了」）。
 *
 * <h3>它回答什么</h3>
 * 看板只告诉人「预警数掉了 12%」，不告诉「掉在哪个规则、哪个班、该找谁」。
 * 这个服务把总变化拆成各维度的贡献，并按贡献绝对值排序，让人一眼看到主要来源。
 *
 * <h3>为什么不用模型</h3>
 * 归因用的是可加性拆解：按维度分组求两期差值再排序。这是算术，不是预测。
 * 好处是每个数字都能被逐行核对——错了能自己看出来，而不是面对一个
 * 说不清来源的「重要度分数」。Power BI 的 Explain the decrease、
 * 观远 BI 的智能归因都是这个路子。
 *
 * <h3>口径必须交代</h3>
 * 每个结论都带上对比基准、样本行数与数据缺口标记。缺数据时说「数据不足」，
 * 不给一个看起来精确的 0——那会让人误以为"这个维度确实没变化"。
 */
@Service
public class AttributionService {

    private static final Logger log = LoggerFactory.getLogger(AttributionService.class);

    /** 预警库路由（campus_realtime_{scene}）。 */
    private final com.campus.analytics.config.AttributionJdbcRouter router;

    /** 业务库路由（campus_data_{scene}）。消费额/就诊量/入职人数在那边。 */
    private final com.campus.analytics.config.AttributionJdbcRouter bizRouter;

    /* 两个参数都要 @Qualifier：容器里同类型有两个 bean（预警库 / 业务库），
     * 只给第二个加限定名会让第一个按类型解析失败——
     * 报错是「required a single bean, but 2 were found」，看起来像缺 bean 其实是多了。 */
    public AttributionService(@Qualifier("attributionJdbcRouter")
                              com.campus.analytics.config.AttributionJdbcRouter router,
                              @Qualifier("attributionBizJdbcRouter")
                              com.campus.analytics.config.AttributionJdbcRouter bizRouter) {
        this.router = router;
        this.bizRouter = bizRouter;
    }

    /**
     * 通用指标归因。
     *
     * <h3>为什么不做成一个通用 SQL 构造器</h3>
     * 三个指标的日期列、维度列、度量方式都不同（消费按天汇总金额、就诊按天计数、
     * 入职按月计数）。硬抽一个元数据驱动的构造器会让「本期/上期」的边界规则
     * 藏进字符串拼接，出错时只能看日志猜。这里每个指标写一段明确的 SQL，
     * 出错能一眼看出是哪一句。
     *
     * @param metric warning / consume / visit / hire
     */
    public Map<String, Object> attributByMetric(String metric, int days, String dimension) {
        String m = metric == null ? "warning" : metric.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (m) {
            case "consume" -> consumeAttribution(days, dimension);
            case "visit" -> visitAttribution(days, dimension);
            case "hire" -> hireAttribution(days);
            default -> warningAttribution(days, dimension);
        };
    }

    /** 消费额归因：按商户类型拆解。校园的 ODS 消费流水在 campus_data_campus。 */
    private Map<String, Object> consumeAttribution(int days, String dimension) {
        int span = Math.max(1, Math.min(90, days));
        String dim = switch (dimension == null ? "merchant" : dimension) {
            case "type" -> "merchant_type";
            default -> "merchant";
        };
        return genericAttribution("consume", "消费金额", "元", dim,
                dim.equals("merchant") ? "商户" : "商户类型", span,
                "SELECT sum(amount) FROM ods_consume WHERE consume_at::date BETWEEN ? AND ?",
                "SELECT " + dim + " AS k, sum(amount) AS c FROM ods_consume "
                        + "WHERE consume_at::date BETWEEN ? AND ? GROUP BY " + dim,
                true);
    }

    /** 就诊量归因：按科室拆解。医院的就诊记录在 campus_data_hospital。 */
    private Map<String, Object> visitAttribution(int days, String dimension) {
        int span = Math.max(1, Math.min(90, days));
        String dim = switch (dimension == null ? "dept" : dimension) {
            case "emergency" -> "CASE WHEN v.is_emergency THEN '急诊' ELSE '普通' END";
            // 显示科室名而不是 id：归因结论是给人看的，
            // 「33% 来自科室 1」不如「来自心血管内科」能让人立刻判断该找谁
            default -> "c.dept_name";
        };
        return genericAttribution("visit", "就诊量", "次", dim,
                dim.contains("is_emergency") ? "就诊类型" : "科室", span,
                "SELECT count(*) FROM hos_visit v WHERE v.visit_date BETWEEN ? AND ?",
                "SELECT " + dim + " AS k, count(*) AS c FROM hos_visit v "
                        + "LEFT JOIN hos_clinic_dept c ON c.dept_id = v.dept_id "
                        + "WHERE v.visit_date BETWEEN ? AND ? GROUP BY " + dim,
                false);
    }

    /** 入职人数归因：按部门拆解。企业员工表在 campus_data_enterprise。 */
    private Map<String, Object> hireAttribution(int days) {
        int span = Math.max(1, Math.min(365, days));
        // 同上：按部门名拆解，不用 id
        return genericAttribution("hire", "入职人数", "人", "d.dept_name", "部门", span,
                "SELECT count(*) FROM ent_employee e WHERE e.hire_date BETWEEN ? AND ?",
                "SELECT d.dept_name AS k, count(*) AS c FROM ent_employee e "
                        + "LEFT JOIN ent_department d ON d.dept_id = e.dept_id "
                        + "WHERE e.hire_date BETWEEN ? AND ? GROUP BY d.dept_name",
                false);
    }

    /**
     * 通用两期对比。
     *
     * @param sumBased true 表示度量是金额（用 sum 值展示），false 表示计数
     */
    private Map<String, Object> genericAttribution(String metric, String metricLabel, String unit,
                                                   String dimCol, String dimLabel, int span,
                                                   String totalSql, String groupSql, boolean sumBased) {
        LocalDate today = LocalDate.now();
        LocalDate curStart = today.minusDays(span - 1L);
        LocalDate prevStart = curStart.minusDays(span);
        LocalDate prevEnd = curStart.minusDays(1L);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sceneId", currentSceneKey());
        out.put("metric", metric);
        out.put("metricLabel", metricLabel);
        out.put("unit", unit);
        out.put("dimension", dimLabel);
        out.put("periodDays", span);
        out.put("currentRange", curStart + " ~ " + today);
        out.put("previousRange", prevStart + " ~ " + prevEnd);

        try {
            JdbcTemplate biz = bizRouter.forScene(currentSceneKey());
            double current = number(biz.queryForObject(totalSql, Double.class,
                    java.sql.Date.valueOf(curStart), java.sql.Date.valueOf(today)));
            double previous = number(biz.queryForObject(totalSql, Double.class,
                    java.sql.Date.valueOf(prevStart), java.sql.Date.valueOf(prevEnd)));
            out.put("current", round2(current));
            out.put("previous", round2(previous));
            double delta = current - previous;
            out.put("delta", round2(delta));
            out.put("changeRate", previous == 0 ? null : round2(delta * 100 / previous));

            if (current == 0 && previous == 0) {
                out.put("status", "no-data");
                out.put("conclusion", "最近 " + (span * 2) + " 天没有" + metricLabel + "记录，无法归因。");
                out.put("dimensions", List.of());
                return out;
            }

            Map<String, Double> cur = groupValues(biz, groupSql, curStart, today);
            Map<String, Double> prev = groupValues(biz, groupSql, prevStart, prevEnd);
            java.util.Set<String> keys = new java.util.LinkedHashSet<>();
            keys.addAll(cur.keySet());
            keys.addAll(prev.keySet());

            List<Map<String, Object>> rows = new ArrayList<>();
            double absSum = 0;
            for (String k : keys) {
                double c = cur.getOrDefault(k, 0.0);
                double p = prev.getOrDefault(k, 0.0);
                double d = c - p;
                absSum += Math.abs(d);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", k == null || k.isBlank() ? "未分类" : k);
                row.put("current", round2(c));
                row.put("previous", round2(p));
                row.put("delta", round2(d));
                rows.add(row);
            }
            rows.sort(java.util.Comparator.comparingDouble(
                    (Map<String, Object> r) -> Math.abs((Double) r.get("delta"))).reversed());
            for (Map<String, Object> r : rows) {
                double d = (Double) r.get("delta");
                r.put("share", absSum == 0 ? 0.0 : round2(Math.abs(d) * 100 / absSum));
            }
            out.put("dimensions", rows);
            out.put("status", "ok");
            out.put("conclusion", buildBizConclusion(metricLabel, unit, delta, previous, rows, dimLabel));
            out.put("derivationApplied", false);
        } catch (Exception e) {
            log.warn("{} 归因失败：{}", metric, e.getMessage());
            out.put("status", "unavailable");
            out.put("conclusion", "归因数据暂时取不到（" + e.getMessage() + "），稍后重试。");
            out.put("dimensions", List.of());
        }
        return out;
    }

    private double number(Double v) {
        return v == null ? 0.0 : v;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private Map<String, Double> groupValues(JdbcTemplate t, String sql, LocalDate from, LocalDate to) {
        Map<String, Double> out = new LinkedHashMap<>();
        t.query(sql, rs -> {
            String k = rs.getString("k");
            out.put(k == null ? "未分类" : k, rs.getDouble("c"));
        }, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
        return out;
    }

    private String buildBizConclusion(String label, String unit, double delta, double previous,
                                      List<Map<String, Object>> rows, String dimLabel) {
        if (Math.abs(delta) < 0.01) {
            return "与上一周期持平，没有显著变化。";
        }
        String dir = delta > 0 ? "上升" : "下降";
        String pct = previous == 0 ? "" : " " + Math.abs(round2(delta * 100 / previous)) + "%";
        String main = "";
        if (!rows.isEmpty()) {
            Map<String, Object> top = rows.get(0);
            double topDelta = (Double) top.get("delta");
            if (Math.abs(topDelta) >= 0.01) {
                main = "，其中 " + top.get("share") + "% 来自「" + top.get("name") + "」（" + dimLabel + "）"
                        + (topDelta > 0 ? "增加 " : "减少 ") + Math.abs(round2(topDelta)) + unit;
            }
        }
        return "本期" + label + dir + Math.abs(round2(delta)) + unit + pct + main + "。";
    }

    /**
     * 当前请求该用的连接。
     *
     * <p>直接从请求头取场景，不走 ThreadLocal：那条路径依赖过滤器执行顺序，
     * 实测出现过「三家场景返回同一份归因数」——请求全部落到默认库却没有报错。
     * 显式取值后，落错库会立刻表现为「查的是自己那份」。
     *
     * <p>没有请求上下文（定时任务）或场景不在三库内时用 campus。
     */
    private JdbcTemplate jdbc() {
        String scene = null;
        try {
            var attrs = RequestContextHolder.getRequestAttributes();
            if (attrs instanceof ServletRequestAttributes s) {
                scene = s.getRequest().getHeader("X-User-Scene");
            }
        } catch (Throwable ignored) {
            // 无 web 上下文
        }
        return router.forScene(scene);
    }

    /** 便于诊断：当前选中的场景键。 */
    private String currentSceneKey() {
        try {
            var attrs = RequestContextHolder.getRequestAttributes();
            if (attrs instanceof ServletRequestAttributes s) {
                String v = s.getRequest().getHeader("X-User-Scene");
                if (v != null && !v.isBlank()) {
                    return v.trim().toLowerCase(java.util.Locale.ROOT);
                }
            }
        } catch (Throwable ignored) {
            // 无 web 上下文
        }
        return "campus";
    }

    /**
     * 预警数变化归因。
     *
     * @param days 对比周期长度（默认 7 天：本期最近 N 天 vs 上一个 N 天）
     * @param dimension 拆解维度：rule（规则）/ level（等级）/ status（处置状态）
     */
    public Map<String, Object> warningAttribution(int days, String dimension) {
        int span = Math.max(1, Math.min(90, days));
        String dim = switch (dimension == null ? "rule" : dimension) {
            case "level" -> "level";
            case "status" -> "status";
            default -> "rule_code";
        };
        String dimLabel = switch (dim) {
            case "level" -> "等级";
            case "status" -> "处置状态";
            default -> "规则";
        };

        LocalDate today = LocalDate.now();
        LocalDate curStart = today.minusDays(span - 1L);
        LocalDate prevStart = curStart.minusDays(span);
        LocalDate prevEnd = curStart.minusDays(1L);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sceneId", currentSceneKey());
        out.put("metric", "warningCount");
        out.put("metricLabel", "预警数量");
        out.put("dimension", dimLabel);
        out.put("periodDays", span);
        out.put("currentRange", curStart + " ~ " + today);
        out.put("previousRange", prevStart + " ~ " + prevEnd);

        try {
            long current = countTotal(curStart, today);
            long previous = countTotal(prevStart, prevEnd);
            out.put("current", current);
            out.put("previous", previous);
            long delta = current - previous;
            out.put("delta", delta);
            out.put("changeRate", previous == 0 ? null : Math.round(delta * 1000.0 / previous) / 10.0);

            if (current == 0 && previous == 0) {
                out.put("status", "no-data");
                out.put("conclusion", "最近 " + (span * 2) + " 天没有预警记录，无法归因。");
                out.put("dimensions", List.of());
                return out;
            }

            // 两期按维度计数，再求差
            Map<String, Long> curByDim = groupCount(dim, curStart, today);
            Map<String, Long> prevByDim = groupCount(dim, prevStart, prevEnd);

            java.util.Set<String> keys = new java.util.LinkedHashSet<>();
            keys.addAll(curByDim.keySet());
            keys.addAll(prevByDim.keySet());

            List<Map<String, Object>> rows = new ArrayList<>();
            long absSum = 0;
            for (String k : keys) {
                long c = curByDim.getOrDefault(k, 0L);
                long p = prevByDim.getOrDefault(k, 0L);
                long d = c - p;
                absSum += Math.abs(d);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", k == null || k.isBlank() ? "未分类" : k);
                row.put("current", c);
                row.put("previous", p);
                row.put("delta", d);
                rows.add(row);
            }
            // 按贡献绝对值排序：先说影响最大的那一项
            rows.sort(Comparator.comparingLong((Map<String, Object> r) -> Math.abs((Long) r.get("delta"))).reversed());
            // 贡献占比：用绝对值之和做分母，避免正负相抵后分母失真
            for (Map<String, Object> r : rows) {
                long d = (Long) r.get("delta");
                r.put("share", absSum == 0 ? 0.0 : Math.round(Math.abs(d) * 1000.0 / absSum) / 10.0);
            }
            out.put("dimensions", rows);
            out.put("status", "ok");
            out.put("conclusion", buildConclusion(delta, previous, rows, dimLabel));
            out.put("derivationApplied", false);
        } catch (Exception e) {
            // 数据源不可用与「确实没数据」是两件事：前者要让看的人知道是取数失败
            log.warn("预警归因失败：{}", e.getMessage());
            out.put("status", "unavailable");
            out.put("conclusion", "归因数据暂时取不到（" + e.getMessage() + "），稍后重试。");
            out.put("dimensions", List.of());
        }
        return out;
    }

    private long countTotal(LocalDate from, LocalDate to) {
        Long n = jdbc().queryForObject(
                "SELECT count(*) FROM warning_event WHERE biz_date BETWEEN ? AND ?",
                Long.class, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
        return n == null ? 0L : n;
    }

    private Map<String, Long> groupCount(String dim, LocalDate from, LocalDate to) {
        Map<String, Long> out = new LinkedHashMap<>();
        jdbc().query("SELECT " + dim + " AS k, count(*) AS c FROM warning_event "
                        + "WHERE biz_date BETWEEN ? AND ? GROUP BY " + dim,
                rs -> {
                    String k = rs.getString("k");
                    out.put(k == null ? "未分类" : k, rs.getLong("c"));
                },
                java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
        return out;
    }

    /** 一句话结论：变化方向 + 主因维度 + 占比。 */
    private String buildConclusion(long delta, long previous, List<Map<String, Object>> rows, String dimLabel) {
        if (delta == 0) {
            return "与上一周期持平，没有显著变化。";
        }
        String dir = delta > 0 ? "上升" : "下降";
        String pct = previous == 0 ? "" : " " + Math.abs(Math.round(delta * 1000.0 / previous) / 10.0) + "%";
        String main = "（各维度变化相互抵消，无单一主因）";
        if (!rows.isEmpty()) {
            Map<String, Object> top = rows.get(0);
            long topDelta = (Long) top.get("delta");
            if (topDelta != 0) {
                main = "，其中 " + top.get("share") + "% 来自「" + top.get("name") + "」（" + dimLabel + "）"
                        + (topDelta > 0 ? "增加 " : "减少 ") + Math.abs(topDelta) + " 条";
            }
        }
        return "本期预警" + dir + Math.abs(delta) + " 条" + pct + main + "。";
    }
}
