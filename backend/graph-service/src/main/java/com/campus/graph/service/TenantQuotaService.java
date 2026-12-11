package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.config.TenantProperties;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.engine.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.campus.graph.service.ratelimit.EventRateCounter;
import com.campus.graph.service.ratelimit.LocalEventRateCounter;

import java.util.List;
import java.util.Map;

/**
 * 租户配额与名单判定（docs/第七轮多租户配置隔离设计.md §3）。
 *
 * <p>四个维度里三个拒绝、一个收敛，这个差别是刻意的：查询 {@code limit} 传大了是正常用法，
 * 服务端收敛即可；写入超配额是真的不能做。把 limit 也做成拒绝，前端每换一次页面尺寸
 * 就要处理一次错误。
 *
 * <p>三个拒绝共用 42901：调用方的处理动作是同一个（找管理员或等配额），分码只增加判断分支。
 * 消息里带维度与当前/上限值，排查时不需要再去猜是哪个维度撞的。
 *
 * <h3>节点数的口径要说清</h3>
 * 当前值取 {@link GraphStore#counts()}，是<b>全库</b>节点数而不是单租户节点数——
 * 图 id 前缀能区分租户，但存储层没有按前缀聚合的计数接口。多租户部署下这个口径偏保守
 * （租户 A 会因为租户 B 的数据而更早被拒），不会放过超额写入。要精确到单租户需要给
 * GraphStore 加按前缀计数，属于分库那一轮的事（设计 K-05）。这里不假装精确。
 *
 * <h3>事件速率的计数放在哪</h3>
 * 计数委托给 {@link EventRateCounter}：默认进程内窗口（单实例内精确），
 * 配置 {@code graph.tenant.rate-limit-mode=redis} 时换成 Redis 共享计数，
 * 多实例合计不超过上限。两种语义的实际选择随 42901 的 {@code data.mode} 返回，
 * 不让人靠猜——把 local 说成分布式限流会让人按合计口径压测然后对不上账。
 *
 * <p>默认走 local 是部署约束：lite 档不强制依赖 Redis，没有 Redis 时服务必须能起来。
 */
@Service
public class TenantQuotaService {

    private static final Logger log = LoggerFactory.getLogger(TenantQuotaService.class);

    /** 事件速率的窗口长度（秒）。定长窗口，不是滑动窗口。 */
    private static final long WINDOW_SECONDS = 60L;

    /** 配额维度标识，随 42901 的 data.dimension 返回。取值是契约的一部分，不要改。 */
    static final String DIMENSION_SCENES = "scenes";
    static final String DIMENSION_NODES = "nodes";
    static final String DIMENSION_EVENTS = "eventsPerMin";
    static final String DIMENSION_TASKS = "tasks";

    private final TenantProperties props;
    /** 事件速率计数。默认本地窗口，装配时可换成 Redis 共享计数。 */
    private final EventRateCounter rateCounter;
    /**
     * 存储用 {@link ObjectProvider} 惰性取，不在构造期解析。
     *
     * <p>存储实现（Neo4jGraphStore）依赖场景装配，场景装配又依赖本服务做配额判定，
     * 直接注入构成循环。惰性解析把"取存储"推迟到真正需要计数的那一刻，
     * 那时两个 bean 都已就绪。代价是构造期拿不到存储，所以保留一个可空字段。
     */
    private final org.springframework.beans.factory.ObjectProvider<GraphStore> graphStoreProvider;
    private final GraphStore graphStore;

    /** 不接存储的构造：只做名单与场景/limit 判定，供不需要节点数的调用方与单测使用。 */
    public TenantQuotaService(TenantProperties props) {
        this(props, (GraphStore) null);
    }

    /** 直连存储的构造：单测与不装 Spring 的调用方用。速率走本地窗口。 */
    public TenantQuotaService(TenantProperties props, GraphStore graphStore) {
        this(props, graphStore, new LocalEventRateCounter());
    }

    /** 显式指定计数实现：换 Redis 共享计数时用。 */
    public TenantQuotaService(TenantProperties props, GraphStore graphStore, EventRateCounter rateCounter) {
        this.props = props == null ? new TenantProperties() : props;
        this.graphStore = graphStore;
        this.graphStoreProvider = null;
        this.rateCounter = rateCounter == null ? new LocalEventRateCounter() : rateCounter;
    }

    /**
     * Spring 装配入口。
     *
     * <p>为什么用 {@code ObjectProvider} 而不是直接注入 {@link GraphStore}：存储实现依赖
     * 场景装配，场景装配反过来要本服务做配额判定，直接注入会形成循环依赖，容器启动即失败。
     */
    @Autowired
    public TenantQuotaService(TenantProperties props,
                              org.springframework.beans.factory.ObjectProvider<GraphStore> graphStoreProvider,
                              EventRateCounter rateCounter) {
        this.props = props == null ? new TenantProperties() : props;
        this.graphStoreProvider = graphStoreProvider;
        this.graphStore = null;
        this.rateCounter = rateCounter == null ? new LocalEventRateCounter() : rateCounter;
    }

    // ------------------------------------------------------------------ 名单

    /**
     * 部署期准入：名单非空时，名单外租户一律拒绝（40005）。
     *
     * <p>名单为空表示不启用，与改造前行为一致。这条不是"容错"而是兼容性要求：
     * 既有部署没有这个配置，不能让升级本身把服务锁死。
     */
    public void assertTenantAllowed(String tenantId) {
        List<String> allowed = props.getAllowlist().getTenantIds();
        if (allowed == null || allowed.isEmpty()) {
            return;
        }
        if (tenantId == null || !allowed.contains(tenantId)) {
            throw new BizException(ErrorCode.TENANT_NOT_ALLOWED, "租户 " + tenantId + " 不在准入名单内");
        }
    }

    /** 当前上下文租户的准入判定。 */
    public void assertCurrentTenantAllowed() {
        assertTenantAllowed(TenantContext.currentOrDefault());
    }

    /**
     * 运行期熔断：该租户该场景已被停用则拒绝，同租户其他场景不受影响。
     *
     * <p>用 40005 而不是 42901：熔断不是配额撞线，等一会儿也不会恢复，得有人改配置。
     * 与 allowlist 同码是因为调用方动作一致（找管理员），消息里区分。
     */
    public void assertSceneAllowed(String tenantId, String sceneId) {
        if (sceneId == null || sceneId.isBlank()) {
            return;
        }
        List<String> blocked = props.blocklistFor(tenantId).getSceneIds();
        if (blocked != null && blocked.contains(sceneId)) {
            throw new BizException(ErrorCode.TENANT_NOT_ALLOWED,
                    "场景 " + sceneId + " 已被租户 " + tenantId + " 熔断");
        }
    }

    /** 接入方 IP 是否被封禁。 */
    public boolean isIpBlocked(String tenantId, String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        List<String> blocked = props.blocklistFor(tenantId).getIps();
        return blocked != null && blocked.contains(ip.trim());
    }

    // ------------------------------------------------------------------ 配额

    /**
     * 场景数配额：加载期判定，超限拒绝，调用方保持旧版本继续服务（设计 §3.1）。
     *
     * @param requested 目标场景总数（含正在加载的这个）
     */
    public void assertSceneCount(String tenantId, int requested) {
        int max = quotaOf(tenantId).getMaxScenes();
        if (requested > max) {
            throw BizException.of(ErrorCode.TENANT_QUOTA_EXCEEDED,
                    "场景数超限：当前 " + requested + "，上限 " + max,
                    details(tenantId, DIMENSION_SCENES, requested, max));
        }
    }

    /**
     * 图节点数配额：写入前判定，超限拒绝。
     *
     * @param adding 本次要写入的节点数
     */
    public void assertNodeQuota(String tenantId, long adding) {
        int max = quotaOf(tenantId).getMaxNodes();
        long current = currentNodesOf(tenantId);
        if (current < 0) {
            // 数不出来就拒：把"数不出来"当"没超限"是最危险的静默放宽
            throw BizException.of(ErrorCode.TENANT_QUOTA_EXCEEDED,
                    "无法统计租户 " + tenantId + " 的节点数，拒绝写入以免超额",
                    details(tenantId, DIMENSION_NODES, -1L, max));
        }
        if (current + Math.max(0, adding) > max) {
            java.util.Map<String, Object> d = details(tenantId, DIMENSION_NODES, current, max);
            d.put("adding", Math.max(0, adding));
            throw BizException.of(ErrorCode.TENANT_QUOTA_EXCEEDED,
                    "图节点数超限：当前 " + current + "，本次写入 " + Math.max(0, adding) + "，上限 " + max, d);
        }
    }

    /**
     * 每租户任务数配额：接单发布前判定（§104 E3-8）。
     *
     * <p>与节点数配额分开：节点数是存储容量，任务数是业务规模。发布一个任务会连带建点建边，
     * 但真正想限制的是"这个租户能挂多少个任务"，而不是"图里有多少个点"——后者混进了
     * 学生、课程等与接单无关的点，用它当任务配额会得出与业务无关的拒绝理由。
     *
     * <p>当前任务数由调用方传入：任务点在场景里是配置驱动的类型，本服务不解析场景目录。
     */
    public void assertTaskQuota(String tenantId, long currentTasks) {
        int max = quotaOf(tenantId).getMaxTasks();
        if (currentTasks >= max) {
            java.util.Map<String, Object> d = details(tenantId, DIMENSION_TASKS, currentTasks, max);
            throw BizException.of(ErrorCode.TENANT_QUOTA_EXCEEDED,
                    "任务数超限：当前 " + currentTasks + "，上限 " + max, d);
        }
    }

    /**
     * 事件速率：每租户每分钟上限，超限限流。
     *
     * <p>窗口是"当前这一分钟"的定长窗口，不是滑动窗口。定长窗口在分钟边界可能出现
     * 两倍瞬时通过，但实现与排查都更简单；本项目的写入是批量导入与低频事件，
     * 边界抖动不构成实际问题。
     */
    public void acquireEvent(String tenantId) {
        int max = quotaOf(tenantId).getMaxEventsPerMin();
        String key = tenantId == null ? TenantContext.DEFAULT : tenantId;
        long used = rateCounter.incrementAndGet("tenant:" + key, WINDOW_SECONDS);
        if (used > max) {
            log.warn("租户 {} 事件速率超限：本分钟 {} 条，上限 {}", key, used, max);
            java.util.Map<String, Object> d = details(key, DIMENSION_EVENTS, used, max);
            d.put("mode", rateCounter.mode());
            throw BizException.of(ErrorCode.TENANT_QUOTA_EXCEEDED,
                    "事件速率超限：本分钟 " + used + " 条，上限 " + max, d);
        }
    }

    /**
     * 单次查询 limit 收敛：超限收敛到上限并返回 clamped 标志，不拒绝。
     *
     * <p>取租户上限与全局查询上限的较小值：全局上限是性能红线（ADR-01 的 500），
     * 租户上限只能更严，不能突破红线。
     */
    public ClampResult clampLimit(String tenantId, int requested, int globalMaxLimit) {
        int tenantMax = quotaOf(tenantId).getMaxLimit();
        int effective = Math.min(Math.max(1, tenantMax), Math.max(1, globalMaxLimit));
        if (requested > effective) {
            return new ClampResult(effective, true);
        }
        return new ClampResult(requested, false);
    }

    /** 当前生效配额，供运维查询接口展示。 */
    public TenantProperties.Quota quotaOf(String tenantId) {
        return props.quotaFor(tenantId);
    }

    /**
     * 当前限流语义，供运维核对。
     *
     * <p>返回值来自计数实现本身（{@code local} / {@code redis}），不是写死的常量：
     * 语义由「计数放在哪」决定，配置改了而这里还是老值，等于给了一份骗人的自述。
     */
    public String rateLimitMode() {
        return rateCounter.mode();
    }

    /** 清空速率计数。测试用，生产不需要。 */
    public void resetRateWindows() {
        rateCounter.reset();
    }

    /** 当前存储实例；Spring 装配下惰性解析，直连构造下就是构造参数。 */
    private GraphStore store() {
        if (graphStore != null) {
            return graphStore;
        }
        return graphStoreProvider == null ? null : graphStoreProvider.getIfAvailable();
    }

    /**
     * 该租户的节点数。
     *
     * <p>走存储的按前缀口径（{@link GraphStore#countNodesOfTenant}），不是全库计数：
     * 改造前用全库数，租户 A 会因为租户 B 的数据更早被拒——方向偏保守不会写坏数据，
     * 但拒绝理由对不上，也没有实现"每租户配额"这件事。
     *
     * <p>存储不支持按租户计数时返回 -1，由调用方决定怎么处理，这里不擅自回落到全库数。
     */
    private long currentNodesOf(String tenantId) {
        GraphStore store = store();
        if (store == null) {
            return 0L;
        }
        try {
            return store.countNodesOfTenant(tenantId);
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "读取图节点数失败：" + e.getMessage());
        }
    }

    /**
     * 配额拒绝的结构化明细。
     *
     * <p>键名是契约的一部分（docs/API契约.md §4 错误码表）：前端按 dimension 分流文案，
     * 按 current/limit 说明差距。四个维度共用 42901，没有这几个字段前端只能显示一句
     * "配额超限"，用户不知道该等多久、该找谁。
     */
    private static java.util.Map<String, Object> details(String tenantId, String dimension,
                                                         long current, int limit) {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("tenant", tenantId == null ? TenantContext.DEFAULT : tenantId);
        map.put("dimension", dimension);
        map.put("current", current);
        map.put("limit", limit);
        return map;
    }

    /** 收敛结果。clamped 为 true 表示请求值被收敛过。 */
    public record ClampResult(int limit, boolean clamped) {
    }
}
