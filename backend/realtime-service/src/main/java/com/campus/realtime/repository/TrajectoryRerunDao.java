package com.campus.realtime.repository;

import com.campus.realtime.common.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 重跑用的只读查询（读已发告警的去重键）。
 *
 * <p>为什么单开一个 DAO 而不是往 {@link WarningRepository} 里加方法：那个类是告警读写的
 * 公共入口，六个调用点都依赖它的语义。重跑是低频运维动作，为它改公共类会让"告警列表为什么
 * 变了"这类问题多一个排查方向；只读查询单独一个类，改它影响不到在线链路。
 *
 * <p>为什么按 {@code detail_json} 读而不是按 {@code (rule_code, bucket)} 反拼去重键：
 * 键格式在判定侧有四种形状（带围栏码 / 不带 / 滞留 / 横跳），在仓储侧再拼一遍等于维护
 * 第二份格式定义，两处一旦漂移，重跑就会把"已告警过"判成"新异常"。这里只取字符串，
 * 解析留在调用方一处做。
 *
 * <p>租户只从上下文取：跨租户重跑必须显式切租户，不接受调用方参数覆盖。
 */
@Repository
public class TrajectoryRerunDao {

    private final JdbcTemplate jdbc;

    public TrajectoryRerunDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 读某条规则当前的 {@code params_json}。
     *
     * <p>重跑必须与在线判定用同一份阈值，否则"重跑说 3 条、在线报了 2 条"永远对不上，
     * 而这类偏差正是重跑工具存在的理由。不复用 {@code WarningRuleRepository.findAll()}：
     * 那个方法只解析消费规则的三字段，装不下轨迹阈值；也不往它上面加方法——重跑是低频运维动作，
     * 为它改公共类会让"规则列表为什么变了"多一个排查方向。
     *
     * @return 原始 JSON；规则不存在时返回 null（调用方回退出厂默认值）
     */
    public String findRuleParamsJson(String ruleCode) {
        List<String> rows = jdbc.queryForList(
                "SELECT params_json FROM warning_rule WHERE rule_code=?", String.class, ruleCode);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 查某主体在时间窗内已落库告警的明细 JSON。
     *
     * @param from 窗口起点（含），null 表示不限
     * @param to   窗口终点（不含），null 表示不限
     */
    public List<String> findDetailJsons(String subjectType, String subjectId,
                                        LocalDateTime from, LocalDateTime to) {
        StringBuilder sql = new StringBuilder(
                "SELECT detail_json FROM warning_event WHERE tenant_id=? AND subject_type=? AND subject_id=?");
        List<Object> args = new ArrayList<>();
        args.add(TenantContext.get());
        args.add(subjectType);
        args.add(subjectId);
        if (from != null) {
            sql.append(" AND occurred_at >= ?");
            args.add(Timestamp.valueOf(from));
        }
        if (to != null) {
            sql.append(" AND occurred_at < ?");
            args.add(Timestamp.valueOf(to));
        }
        return jdbc.queryForList(sql.toString(), String.class, args.toArray());
    }
}
