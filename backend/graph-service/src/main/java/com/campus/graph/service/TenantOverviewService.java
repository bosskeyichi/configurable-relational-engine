package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.dao.AuditOperationDao;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.engine.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 跨租户运营看板（第七轮 K-06）：平台方只读查看各租户的图规模聚合。
 *
 * <h3>三条硬约束，写在这里是为了让改代码的人先看到</h3>
 * <ol>
 *   <li><b>只读</b>。本类只调 {@code counts()}，不碰任何写入方法。跨租户的写权限一旦存在，
 *       一次误操作就能改到别的租户——只读是"看得到"与"改得动"之间唯一可靠的边界。</li>
 *   <li><b>必须显式切租户</b>。每个租户的数字都在 {@link TenantContext#callAs} 里取，
 *       不依赖请求线程当前上下文。靠"当前租户恰好是谁"来取数，在网关透传异常时会
 *       静默把 A 的数字挂到 B 名下——这种错没有异常、只有错误的报表。</li>
 *   <li><b>每笔带 tenantId</b>。聚合值单独给一份总和，但明细行必须逐条带租户标识：
 *       平台方要按租户追责，只有一个总数等于没有信息。</li>
 * </ol>
 *
 * <h3>为什么审计写成一条平台级记录，而不是每个租户一条</h3>
 * 一次调用是一次行为，应该产生一条痕迹。按租户拆成 N 条会把"谁在什么时候调了一次看板"
 * 打散成 N 条互不关联的行，事后反而拼不出这次调用。租户列表放进 detail。
 *
 * <p>审计本身也在租户上下文里写：{@code audit_operation.tenant_id} 是 NOT NULL，
 * 而平台级调用的当前租户可能就是 default；用平台视角租户写，明细里带被查租户。
 */
@Service
public class TenantOverviewService {

    private static final Logger log = LoggerFactory.getLogger(TenantOverviewService.class);

    /** 审计 op 码。与 REPLAY / RESET_FAILED 同一张表、同一套枚举口径。 */
    public static final String OP_TENANT_OVERVIEW = "TENANT_OVERVIEW";

    /** 单次最多查多少个租户。防止一次请求把全部租户数据扫一遍拖垮服务。 */
    static final int MAX_TENANTS = 50;

    private final GraphStore graphStore;
    private final AuditOperationDao auditDao;

    public TenantOverviewService(GraphStore graphStore, AuditOperationDao auditDao) {
        this.graphStore = graphStore;
        this.auditDao = auditDao;
    }

    /**
     * 汇总指定租户的图规模。
     *
     * @param tenantIds 目标租户；为空时只查 {@code default}
     * @param operator  调用方标识（内部令牌调用记 "internal-token"），写进审计
     */
    public Map<String, Object> overview(List<String> tenantIds, String operator) {
        List<String> targets = normalize(tenantIds);

        List<Map<String, Object>> rows = new ArrayList<>();
        long totalNodes = 0;
        long totalEdges = 0;

        for (String tenantId : targets) {
            // 按租户口径取节点数：{@code counts()} 是<b>全库</b>计数（注释写明留给
            // /actuator 与图未就绪判断），用它算逐租户用量会让所有租户返回同一个数。
            // 实测改造前 default 与 t2 都是 225——这个数对运维判断配额占用毫无意义，
            // 比不显示更糟：看起来有数据，实际是错的。
            long nodes = TenantContext.callAs(tenantId, () -> graphStore.countNodesOfTenant(tenantId));
            boolean nodesAvailable = nodes >= 0L;
            // 边数没有按租户口径的存储方法：如实标 null，不拿全库边数充数。
            // 用全库边数会让每个租户都显示同一个值，与节点数改造前是同一个错误。
            Long edges = null;
            if (nodesAvailable) {
                totalNodes += nodes;
            }

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tenantId", tenantId);
            // 字段名带 used 前缀：与 /quota 的 maxNodes 摆在一起时不会被读反
            row.put("usedNodes", nodesAvailable ? nodes : null);
            row.put("usedEdges", edges);
            if (!nodesAvailable) {
                row.put("usageNote", "存储实现不支持按租户计数（countNodesOnTenant 返回 -1），"
                        + "不回落全库数也不按 0 处理");
            }
            rows.add(row);
        }

        Map<String, Object> aggregate = new LinkedHashMap<>();
        aggregate.put("tenantCount", rows.size());
        // 汇总只在所有租户都数得出来时才有意义；有任一租户数不出来就标 null，
        // 否则汇总值会把"缺一个租户"藏成一个看起来正常的偏小数
        boolean allCounted = rows.stream().allMatch(r -> r.get("usedNodes") != null);
        aggregate.put("usedNodes", allCounted ? totalNodes : null);
        aggregate.put("usedEdges", null);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tenants", rows);
        out.put("aggregate", aggregate);
        out.put("scope", "cross-tenant");

        // 审计留痕：写入失败只告警不抛（与 AuditOperationDao 的既有约定一致），
        // 但这条调用必须留下"谁在什么时候看了哪些租户"。
        //
        // 必须在显式租户上下文里写：AuditOperationDao.record 内部取 TenantContext.get(),
        // 而本方法上面的 callAs 已经退出了租户作用域。不在上下文里直接调，会被
        // TenantContext.get() 抛 IllegalStateException，然后被 DAO 的 catch 吞成
        // "写入失败"——审计静默不落库，而报表照常返回。这个缺陷是测试抓出来的：
        // 用例断言"一次调用一条记录"时拿到 0 条。平台级审计记在 default 名下。
        // auditDao 为 null 表示未装审计（离线脚本、单测直连构造）。
        // 直接 NPE 会让"看板取数"这个只读动作因为审计缺失而整体失败——
        // 审计是旁路，不该成为主流程的前置条件。
        if (auditDao != null) {
            boolean recorded = TenantContext.callAs(TenantContext.DEFAULT,
                    () -> auditDao.record(OP_TENANT_OVERVIEW, null, null, null, "read",
                            rows.size(), rows.size(), operator,
                            "tenants=" + String.join(",", targets)));
            if (!recorded) {
                log.warn("跨租户看板审计写入失败 operator={} tenants={}", operator, targets);
            }
        }

        return out;
    }

    /**
     * 规整入参：去空、去重、保序、限量，并逐个校验租户 id 合法性。
     *
     * <p>非法 id 直接拒（40005）而不是跳过：跳过会让调用方以为"这个租户没数据"，
     * 而实际是 id 写错了。这类静默忽略在报表场景里最难发现。
     */
    private List<String> normalize(List<String> tenantIds) {
        List<String> raw = new ArrayList<>();
        if (tenantIds == null || tenantIds.isEmpty()) {
            raw.add(TenantContext.DEFAULT);
        } else {
            for (String t : tenantIds) {
                if (t == null) {
                    continue;
                }
                for (String part : t.split(",")) {
                    if (!part.isBlank()) {
                        raw.add(part.trim());
                    }
                }
            }
            if (raw.isEmpty()) {
                raw.add(TenantContext.DEFAULT);
            }
        }

        List<String> out = new ArrayList<>();
        for (String t : raw) {
            if (!TenantContext.isValid(t)) {
                throw new BizException(ErrorCode.TENANT_INVALID, t);
            }
            if (!out.contains(t)) {
                out.add(t);
            }
        }
        if (out.size() > MAX_TENANTS) {
            throw new BizException(ErrorCode.PARAM_INVALID, "单次最多查询 " + MAX_TENANTS + " 个租户");
        }
        return out;
    }

    /** 供审计断言用：当前已落库的记录条数不在本类暴露，测试直接用 AuditOperationDao。 */
    Instant now() {
        return Instant.now();
    }
}
