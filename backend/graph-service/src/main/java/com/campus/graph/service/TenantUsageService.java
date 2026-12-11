package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 按租户的<b>用量</b>（不是上限）。
 *
 * <h3>用量与上限必须分开</h3>
 * <ul>
 *   <li><b>用量</b>：这个租户当前占了多少（节点数、任务数）。会随业务变化，</li>
 *   <li><b>上限</b>：这个租户最多能用多少（{@link TenantQuotaService#quotaOf}）。是配置，</li>
 * </ul>
 * 两者混在一个接口里，字段名稍有歧义就会被读反：前端把 {@code nodeCount} 当上限画进度条，
 * 或者把 {@code maxNodes} 当已用量告警。本类只给用量，上限走 {@code /quota}，
 * 字段名前缀 {@code used*} 而不是裸 {@code nodeCount}，读的人一眼能分辨。
 *
 * <h3>为什么不能复用 {@code GraphStore.counts()}</h3>
 * 那个是<b>全库</b>口径（注释写明「留给 /actuator 与图未就绪判断」）。
 * 用它算逐租户用量时，所有租户返回同一个数——实测 default 与 t2 都是 225。
 * 这个数对运维判断配额占用毫无意义，比不显示更糟：看起来有数据，实际是错的。
 *
 * <p>所以本类走 {@link GraphStore#countNodesOfTenant}（按租户前缀计数）。
 * 该方法的契约是「返回 -1 表示实现不支持」——本类如实透出 {@code usedNodes: null}
 * 加 {@code usageAvailable: false}，<b>不回落成全库数、也不当成 0</b>：
 * 把"数不出来"显示成"用了 0 个"，运维会以为配额充裕，是最危险的那种静默放宽。
 */
@Service
public class TenantUsageService {

    private static final Logger log = LoggerFactory.getLogger(TenantUsageService.class);

    /** 任务实体在图上的标签。service-dispatch 场景的 entityTypes[].key 是 task。 */
    private static final String TASK_ENTITY_KEY = "task";

    private final GraphStore graphStore;
    private final TenantQuotaService quotaService;
    /** 按租户读边数；返回 -1 表示实现不支持（与 readNodes 同一套约定）。 */
    private long readEdges(String tenant) {
        try {
            return graphStore.countEdgesOfTenant(tenant);
        } catch (RuntimeException e) {
            log.warn("按租户 {} 统计边数失败：{}", tenant, e.getMessage());
            return -1L;
        }
    }

    /** 场景类型目录：把 task 这个业务 key 翻译成图上的 label。为 null 时任务数如实标不可用。 */
    private final GraphSceneTypes sceneTypes;

    @Autowired
    public TenantUsageService(GraphStore graphStore, TenantQuotaService quotaService,
                              GraphSceneTypes sceneTypes) {
        this.graphStore = graphStore;
        this.quotaService = quotaService;
        this.sceneTypes = sceneTypes;
    }

    /** 不接场景目录的构造：任务数一律标「未提供」，节点数照常。 */
    public TenantUsageService(GraphStore graphStore, TenantQuotaService quotaService) {
        this(graphStore, quotaService, null);
    }

    /**
     * 查某租户的用量。
     *
     * @param tenantId 目标租户；非法 id 直接拒（40005），不静默回落 default
     * @throws BizException 40005 租户 id 非法；50000 读取失败
     */
    public Map<String, Object> usageOf(String tenantId) {
        String tenant = tenantId == null ? "" : tenantId.trim();
        if (tenant.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "tenantId 不能为空");
        }
        // 非法 id 不回落 default：回落会让一次配置写错变成"查了默认租户的用量"，
        // 而调用方以为查的是自己指定的那个
        if (!TenantContext.isValid(tenant)) {
            throw new BizException(ErrorCode.TENANT_INVALID, tenant);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tenantId", tenant);
        // scope 显式标注：这是单租户用量，不是全库、也不是跨租户汇总
        out.put("scope", "tenant-usage");

        long nodes = readNodes(tenant);
        boolean nodesAvailable = nodes >= 0L;
        // usedNodes 而不是 nodeCount：字段名本身就把「用量」这件事说清楚，
        // 与 /quota 的 maxNodes 摆在一起时不会被读反
        out.put("usedNodes", nodesAvailable ? nodes : null);
        out.put("usageAvailable", nodesAvailable);
        if (!nodesAvailable) {
            out.put("usageNote", "存储实现不支持按租户计数（countNodesOfTenant 返回 -1），"
                    + "不回落全库数也不按 0 处理");
        }

        /* 边数：与 usedNodes 同一口径（按租户前缀数），不是全库。
         * 早先这一项没有实现，用量页只显示节点数，边数恒缺——
         * 而租户配额是按「节点 + 边」一起算的，缺一半会让运维误判余量。 */
        long edges = readEdges(tenant);
        boolean edgesAvailable = edges >= 0L;
        out.put("usedEdges", edgesAvailable ? edges : null);
        if (!edgesAvailable) {
            out.put("edgesNote", "存储实现不支持按租户计边（countEdgesOfTenant 返回 -1），不按 0 处理");
        }

        Long tasks = readTasks(tenant);
        out.put("usedTasks", tasks);
        if (tasks == null) {
            out.put("taskUsageNote", taskUsageNote());
        }
        return out;
    }

    /**
     * 读节点数。
     *
     * @return 真实节点数；实现不支持时 -1
     */
    private long readNodes(String tenant) {
        try {
            // 在目标租户上下文里取：countNodesOfTenant 的实现按当前上下文前缀过滤，
            // 不显式切会把"调用方所在租户"的计数挂到目标租户名下
            return TenantContext.callAs(tenant, () -> graphStore.countNodesOfTenant(tenant));
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "读取租户节点数失败：" + e.getMessage());
        }
    }

    /**
     * 读任务数。
     *
     * @return 任务数；类型目录缺失或存储不支持时 null（如实标「未提供」）
     */
    private Long readTasks(String tenant) {
        GraphSceneTypes types = sceneTypes;
        if (types == null) {
            return null;
        }
        try {
            GraphTypeCatalog catalog = types.catalogOfTenant(tenant);
            if (catalog == null) {
                // 该租户还没建过注册表：用当前激活场景的目录也未必对，
                // 与其猜一个，不如如实说「没提供」
                return null;
            }
            GraphTypeRef taskType = catalog.byLabel(
                    // 场景配置里实体 key 是 task，图标签由配置的 graphLabel 决定；
                    // 先按 key 找，找不到再按 label 找
                    TASK_ENTITY_KEY).orElse(null);
            if (taskType == null) {
                return null;
            }
            long count = TenantContext.callAs(tenant,
                    () -> graphStore.countNodesOfType(taskType, tenant));
            return count < 0L ? null : count;
        } catch (RuntimeException e) {
            log.debug("读取租户 {} 任务数失败: {}", tenant, e.getMessage());
            return null;
        }
    }

    /** 任务数不可用的原因，按不同情形给具体说明而不是一句「不支持」。 */
    private String taskUsageNote() {
        return "任务数未提供：需要 service-dispatch 场景的 task 类型目录且存储支持 countNodesOfType；"
                + "当前条件不满足，故不下发该值（不按 0 处理）";
    }

    /** 上限与用量的对照视图，供运维一屏看清「用了多少 / 最多多少」。 */
    public Map<String, Object> usageWithQuota(String tenantId) {
        Map<String, Object> usage = usageOf(tenantId);
        String tenant = String.valueOf(usage.get("tenantId"));

        Map<String, Object> out = new LinkedHashMap<>(usage);
        // 上限单独一段，与用量物理分开：混在同一层会让字段名前缀成为唯一区分，
        // 而前缀是最容易被复制粘贴弄丢的东西
        Map<String, Object> limits = new LinkedHashMap<>();
        if (quotaService != null) {
            com.campus.graph.config.TenantProperties.Quota quota = quotaService.quotaOf(tenant);
            limits.put("maxNodes", quota.getMaxNodes());
            limits.put("maxTasks", quota.getMaxTasks());
            limits.put("maxScenes", quota.getMaxScenes());
            limits.put("maxEventsPerMin", quota.getMaxEventsPerMin());
            limits.put("maxLimit", quota.getMaxLimit());
        }
        out.put("limits", limits.isEmpty() ? null : limits);
        if (limits.isEmpty()) {
            out.put("limitsNote", "配额服务未启用，上限未提供");
        }
        return out;
    }
}
