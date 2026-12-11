package com.campus.realtime.service;

import com.campus.realtime.common.BizException;
import com.campus.realtime.common.ErrorCode;
import com.campus.realtime.common.TenantContext;
import com.campus.realtime.core.rule.TrajectoryRuleConfig;
import com.campus.realtime.core.rule.TrajectorySample;
import com.campus.realtime.core.rule.TrajectoryWarningCandidate;
import com.campus.realtime.core.rule.TrajectoryWindowRerun;
import com.campus.realtime.domain.WarningEventRow;
import com.campus.realtime.repository.TrajectoryRerunDao;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 轨迹告警按时间窗重跑的管理端编排（契约 §5.9.1，t26 缺口补齐）。
 *
 * <h3>这一层只做编排，判定与去重一律复用</h3>
 * 窗口裁剪、三态判定（NEW/DUPLICATE/NOT_ANOMALY）、去重键格式全部来自
 * {@link TrajectoryWindowRerun}——那是第六轮 K-02 确认落的纯函数，16 条用例锁着
 * "左闭右开、先裁点再判定、键与在线告警逐字一致"。这里若自己再写一遍判定，
 * 就等于造出第二套口径，而两套口径的差异只会在"重跑说 3 条、在线报了 2 条"时暴露。
 *
 * <h3>已发键从库里读，不按规则反拼</h3>
 * 去重键在判定侧有四种形状（带围栏码 / 不带 / 滞留 / 横跳），仓储侧再拼一遍就是
 * 维护第二份格式定义。这里只从 {@code warning_event.detail_json} 里读出
 * {@code dedupKey} 字段（落库时由 {@code TrajectoryWarningService} 写入），
 * 键的格式定义因此始终只有一处。
 *
 * <h3>dry-run 与 apply 共用同一条判定路径</h3>
 * 两者只在最后一步分叉（是否 {@code persist}）。两套路径迟早给出不同结果，
 * "预演说 4 条、实际 3 条"这种偏差在排障时最耗信任。
 */
@Service
public class TrajectoryWindowRerunService {

    private static final Logger log = LoggerFactory.getLogger(TrajectoryWindowRerunService.class);

    /** 窗口上限 31 天，与事件回放 {@code EventKeyReplayService.MAX_WINDOW_DAYS} 同口径。 */
    public static final int MAX_WINDOW_DAYS = 31;
    public static final String MODE_DRY_RUN = "dry-run";
    public static final String MODE_APPLY = "apply";

    /** 单次重跑的主体数上限。超限不静默截断——截断会让"少算了几个人"看不出来。 */
    public static final int MAX_SUBJECTS = 500;

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final TrajectorySampleSource sampleSource;
    private final TrajectoryRerunDao rerunDao;
    private final TrajectoryWarningService warningService;
    private final ObjectMapper mapper;

    public TrajectoryWindowRerunService(TrajectorySampleSource sampleSource,
                                        TrajectoryRerunDao rerunDao,
                                        TrajectoryWarningService warningService,
                                        ObjectMapper mapper) {
        this.sampleSource = sampleSource == null ? TrajectorySampleSource.empty() : sampleSource;
        this.rerunDao = rerunDao;
        this.warningService = warningService;
        this.mapper = mapper;
    }

    /**
     * 一次重跑请求。参数在控制器里已做形状校验，这里再校验语义（窗口长度、模式、租户）。
     *
     * @param samples 请求内联的轨迹点（subjectId → 点序列），可选。
     *                重跑的两个用途里，"阈值改了拿同一段真实轨迹复算"必须能把点直接带进来——
     *                本服务没有轨迹时序表，若不接受内联点，这个用途就只能靠外部再搭一套存储。
     *                内联点优先于 {@link TrajectorySampleSource}：调用方显式给了数据，
     *                就不该被服务端默认的空来源覆盖。
     */
    public record Request(Instant from, Instant to, List<String> subjectIds, List<String> ruleCodes,
                          List<TrajectoryWarningCandidate.Geofence> fences, String mode, String tenantId,
                          Map<String, List<TrajectorySample>> samples) {

        /** 兼容不带内联点的调用：语义与 {@code samples = null} 一致。 */
        public Request(Instant from, Instant to, List<String> subjectIds, List<String> ruleCodes,
                       List<TrajectoryWarningCandidate.Geofence> fences, String mode, String tenantId) {
            this(from, to, subjectIds, ruleCodes, fences, mode, tenantId, null);
        }
    }

    /**
     * 执行重跑。
     *
     * @return 出参：{@code mode / scanned / wouldCreate / created / skipped / counts / items}
     * @throws BizException 10001 参数非法；30003 未配置内部令牌（由控制器判，这里不重复）
     */
    public Map<String, Object> rerun(Request request) {
        String mode = normalizeMode(request.mode());
        checkWindow(request.from(), request.to());
        String tenantId = request.tenantId();
        if (!TenantContext.isValid(tenantId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "tenantId 非法：" + tenantId);
        }

        // 租户显式切换：仓储的读写一律走 TenantContext，跨租户重跑必须先把上下文换掉。
        // 用 callAs 而不是 set：请求线程会被复用，漏清理就会把租户带到下一个请求上。
        return TenantContext.callAs(tenantId, () -> doRerun(request, mode, tenantId));
    }

    private Map<String, Object> doRerun(Request request, String mode, String tenantId) {
        Map<String, List<TrajectorySample>> inline = request.samples() == null ? Map.of() : request.samples();
        List<String> subjects = request.subjectIds() == null || request.subjectIds().isEmpty()
                // 内联点自带主体清单：只带点不带 subjectIds 时按点里的主体算，不必让调用方写两遍
                ? (inline.isEmpty() ? sampleSource.subjectIds(request.from(), request.to())
                        : List.copyOf(inline.keySet()))
                : request.subjectIds();
        if (subjects.size() > MAX_SUBJECTS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "单次重跑主体数上限 " + MAX_SUBJECTS + "，本次 " + subjects.size());
        }

        Map<String, TrajectoryWarningCandidate.Geofence> fenceBySubject = new LinkedHashMap<>();
        if (request.fences() != null && !request.fences().isEmpty()) {
            // 只支持圆形围栏：多边形围栏在契约 §5.9 里明确不在范围，静默忽略会让
            // "传了围栏却没生效"变成一个查不出原因的空结果。
            for (TrajectoryWarningCandidate.Geofence fence : request.fences()) {
                if (fence == null) {
                    continue;
                }
                if (fence.isPolygon()) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "重跑只接受圆形围栏，收到多边形：" + fence.fenceCode());
                }
                for (String subjectId : subjects) {
                    fenceBySubject.put(subjectId, fence);
                }
            }
        }

        // 判定器每次按库内当前阈值重建：重跑的意义是"拿现在的口径复算这段数据"，
        // 用启动时的阈值快照会让管理端改完参数后重跑结果不变，那比不提供重跑更误导。
        TrajectoryWindowRerun rerun = new TrajectoryWindowRerun(currentConfig());
        Set<String> issued = issuedDedupKeys(subjects, request.from(), request.to());
        Set<String> ruleFilter = request.ruleCodes() == null ? Set.of() : new LinkedHashSet<>(request.ruleCodes());

        List<Map<String, Object>> items = new ArrayList<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put(TrajectoryWindowRerun.Outcome.Status.NEW.name(), 0);
        counts.put(TrajectoryWindowRerun.Outcome.Status.DUPLICATE.name(), 0);
        counts.put(TrajectoryWindowRerun.Outcome.Status.NOT_ANOMALY.name(), 0);

        int scanned = 0;
        int wouldCreate = 0;
        int created = 0;
        int skipped = 0;
        int samples = 0;

        for (String subjectId : subjects) {
            List<TrajectorySample> track = inline.containsKey(subjectId)
                    ? inline.get(subjectId)
                    : sampleSource.load(subjectId, request.from(), request.to());
            if (track == null) {
                track = List.of();
            }
            samples += track.size();
            scanned++;

            TrajectoryWindowRerun.Outcome outcome = rerun.rerun(subjectId, track,
                    request.from(), request.to(), fenceBySubject.get(subjectId), issued);

            String skipReason = null;
            boolean inScope = true;
            if (outcome.isNew() && !ruleFilter.isEmpty()
                    && !ruleFilter.contains(outcome.getCandidate().getRuleCode())) {
                // 命中的规则不在本次请求范围内：算跳过而不是"没异常"，
                // 两种情况的后续动作完全不同（前者换规则再跑，后者说明这段真没事）。
                inScope = false;
                skipReason = "规则不在本次范围：" + outcome.getCandidate().getRuleCode();
            }

            if (inScope) {
                counts.merge(outcome.getStatus().name(), 1, Integer::sum);
            }
            if (inScope && outcome.isNew()) {
                wouldCreate++;
                if (MODE_APPLY.equals(mode)) {
                    Optional<WarningEventRow> row = warningService.persist(outcome.getCandidate());
                    if (row.isPresent()) {
                        created++;
                        issued.add(outcome.getCandidate().getDedupKey());
                    } else {
                        // 预估与实际不一致：唯一键或 Redis 去重挡下了。如实标出来，
                        // 不把 created 硬凑成 wouldCreate——那会让"重跑没写进去"变成看不出来的假成功。
                        skipped++;
                        skipReason = "落库被唯一键或去重挡下（并发重跑或已告警）";
                    }
                }
            } else {
                skipped++;
            }
            items.add(item(outcome, inScope, skipReason));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("mode", mode);
        data.put("tenantId", tenantId);
        data.put("from", request.from().toString());
        data.put("to", request.to().toString());
        // 数据从哪来要如实标：inline 是调用方给的，none 表示没接来源也没带点。
        // 两者都可能有 wouldCreate=0，但结论完全不同（一个"这段真没事"，一个"没有数据可算"）
        data.put("sampleSource", inline.isEmpty() ? sampleSource.kind() : "inline");
        data.put("scanned", scanned);
        data.put("samples", samples);
        data.put("wouldCreate", wouldCreate);
        // created 只在 apply 有意义：dry-run 恒 0，不让前端把"预估"读成"已写入"
        data.put("created", created);
        data.put("skipped", skipped);
        data.put("counts", counts);
        data.put("items", items);
        log.info("轨迹重跑 mode={} tenant={} window=[{}, {}) subjects={} wouldCreate={} created={}",
                mode, tenantId, request.from(), request.to(), scanned, wouldCreate, created);
        return data;
    }

    /**
     * 窗口内已发告警的去重键集合。
     *
     * <p>解析失败只记 WARN 并跳过该行：明细 JSON 是历史数据，格式漂移过；
     * 为一条读不出来的旧行让整次重跑失败，代价与收益不成比例。跳过它的后果是
     * 这条告警可能被重算出 DUPLICATE→NEW，而唯一键仍会挡下重复落库。
     */
    private Set<String> issuedDedupKeys(List<String> subjects, Instant from, Instant to) {
        Set<String> keys = new LinkedHashSet<>();
        LocalDateTime fromLocal = LocalDateTime.ofInstant(from, ZONE);
        LocalDateTime toLocal = LocalDateTime.ofInstant(to, ZONE);
        for (String subjectId : subjects) {
            for (String detail : rerunDao.findDetailJsons("COURIER", subjectId, fromLocal, toLocal)) {
                if (detail == null || detail.isBlank()) {
                    continue;
                }
                try {
                    JsonNode node = mapper.readTree(detail);
                    String key = node.path("dedupKey").asText(null);
                    if (key != null && !key.isBlank()) {
                        keys.add(key);
                    }
                } catch (Exception e) {
                    log.warn("告警明细解析失败，跳过该行的去重键 subject={} err={}", subjectId, e.getMessage());
                }
            }
        }
        return keys;
    }

    private Map<String, Object> item(TrajectoryWindowRerun.Outcome outcome, boolean inScope, String skipReason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("subjectId", outcome.getSubjectId());
        m.put("status", outcome.getStatus().name());
        m.put("sampleCount", outcome.getSampleCount());
        m.put("reason", outcome.getReason());
        if (!inScope) {
            m.put("skippedBy", "RULE_FILTER");
        }
        if (skipReason != null) {
            m.put("skipReason", skipReason);
        }
        TrajectoryWarningCandidate candidate = outcome.getCandidate();
        if (candidate != null) {
            m.put("ruleCode", candidate.getRuleCode());
            m.put("level", candidate.getLevel());
            m.put("dedupKey", candidate.getDedupKey());
            m.put("occurredAt", candidate.getOccurredAt() == null ? null : candidate.getOccurredAt().toString());
        }
        return m;
    }

    /**
     * 当前生效的轨迹判定阈值：优先读库内 {@code TRAJECTORY_DEVIATION} 的 params_json，
     * 读不到或解析失败回退出厂默认值。
     *
     * <p>不抛异常：规则表缺失是"没配置"而不是"请求错了"，此时用出厂默认值复算并继续，
     * 比让整次重跑失败更有用——出厂默认值本身就是标注数据对齐过的那一组。
     */
    private TrajectoryRuleConfig currentConfig() {
        try {
            String params = rerunDao == null ? null
                    : rerunDao.findRuleParamsJson(TrajectoryRuleConfig.RULE_DEVIATION);
            return TrajectoryRuleConfig.fromParamsJson(params);
        } catch (RuntimeException e) {
            log.warn("轨迹规则参数读取失败，重跑回退出厂默认阈值：{}", e.getMessage());
            return TrajectoryRuleConfig.defaults();
        }
    }

    /** 模式归一：只认 dry-run / apply，其他一律拒绝（拼错就默认 apply 等于静默写库）。 */
    private static String normalizeMode(String mode) {
        String m = mode == null || mode.isBlank() ? MODE_DRY_RUN : mode.trim().toLowerCase();
        if (!MODE_DRY_RUN.equals(m) && !MODE_APPLY.equals(m)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "mode 仅支持 dry-run | apply，收到 " + mode);
        }
        return m;
    }

    private static void checkWindow(Instant from, Instant to) {
        if (from == null || to == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "from / to 均必填");
        }
        if (!from.isBefore(to)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "窗口必须 from < to");
        }
        if (Duration.between(from, to).toDays() > MAX_WINDOW_DAYS) {
            throw new BizException(ErrorCode.PARAM_INVALID, "窗口上限 " + MAX_WINDOW_DAYS + " 天");
        }
    }
}
