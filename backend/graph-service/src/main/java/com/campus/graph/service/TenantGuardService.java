package com.campus.graph.service;

import com.campus.graph.config.TenantProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 名单与配额的运维视图（§104 E3-6）。
 *
 * <p>为什么需要它：allowlist 与 blocklist 原来只能通过环境变量与 YAML 查看，
 * 而环境变量注入后「当前生效的到底是什么」没有第二处可核对——运维改完不知道生效没有，
 * 排查时也分不清是名单拦的还是配额拦的。这里返回一次装配后的快照：名单、熔断、配额、
 * 以及每个按租户覆盖项的生效值。
 *
 * <p>只读：名单变更仍走配置发布。把「看」和「改」分开是刻意的——写接口要处理
 * 并发覆盖与回滚，而这两类改动一旦错配比看不见更危险。
 */
@Service
public class TenantGuardService {

    private final TenantProperties props;

    public TenantGuardService(TenantProperties props) {
        this.props = props;
    }

    /** 当前生效的名单、熔断与配额。
     *
     * <p>返回里把「全局默认」与「按租户覆盖后的生效值」都给出：只给生效值时看不出
     * 某个数值是覆盖来的还是默认来的，改配置时就会错把默认值当成本租户的设定。
     */
    public Map<String, Object> snapshot() {
        Map<String, Object> out = new LinkedHashMap<>();

        Map<String, Object> allowlist = new LinkedHashMap<>();
        List<String> allowed = props.getAllowlist().getTenantIds();
        allowlist.put("tenantIds", allowed);
        // 空名单表示不启用，与「名单为空所以拒绝一切」是两件事，这里显式标注
        allowlist.put("enabled", allowed != null && !allowed.isEmpty());
        out.put("allowlist", allowlist);

        Map<String, Object> blocklist = new LinkedHashMap<>();
        blocklist.put("sceneIds", props.getBlocklist().getSceneIds());
        blocklist.put("ips", props.getBlocklist().getIps());
        out.put("blocklist", blocklist);

        out.put("quotaDefault", quotaMap(props.getQuota()));

        Map<String, Object> tenants = new LinkedHashMap<>();
        for (String tenantId : props.getTenants().keySet()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("quota", quotaMap(props.quotaFor(tenantId)));
            // 黑名单是并集不是替换：租户配置不能解除平台级熔断
            item.put("blocklist", Map.of(
                    "sceneIds", props.blocklistFor(tenantId).getSceneIds(),
                    "ips", props.blocklistFor(tenantId).getIps()));
            item.put("hasQuotaOverride", props.getTenants().get(tenantId).getQuota() != null);
            tenants.put(tenantId, item);
        }
        out.put("tenants", tenants);
        return out;
    }

    /** 一个租户的生效配额；未知租户返回全局默认。 */
    public Map<String, Object> quotaOf(String tenantId) {
        return quotaMap(props.quotaFor(tenantId));
    }

    private static Map<String, Object> quotaMap(TenantProperties.Quota q) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("maxScenes", q.getMaxScenes());
        m.put("maxNodes", q.getMaxNodes());
        m.put("maxEventsPerMin", q.getMaxEventsPerMin());
        m.put("maxLimit", q.getMaxLimit());
        m.put("maxTasks", q.getMaxTasks());
        return m;
    }
}
