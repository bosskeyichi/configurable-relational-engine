package com.campus.graph.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 租户配额与黑白名单（docs/第七轮多租户配置隔离设计.md §3）。
 *
 * <p>四类限制的默认值来自设计 §3.1：场景数 8、图节点数 50000、事件速率 6000/分钟、
 * 单次查询上限 500。前三项超限拒绝（42901），第四项收敛不拒绝——查询 limit 传大了是
 * 正常用法，收敛是服务端的本分；写入超配额才是真的不能做。
 *
 * <p>名单分两种语义，不能合并：
 * <ul>
 *   <li>{@code allowlist.tenantIds} 是<b>部署期</b>控制，回答"谁能进来"。空列表表示不启用
 *       （向后兼容：既有部署不配名单时行为与改造前一致）；一旦非空，名单外的租户一律拒绝。</li>
 *   <li>{@code blocklist} 是<b>运行期</b>熔断，回答"进来后哪个出口先关"。场景熔断只停那一个
 *       场景，同租户其他场景照常；IP 熔断用于接入方异常时临时封禁。</li>
 * </ul>
 * 只有 allowlist 时，单个场景出问题只能把整个租户停掉；只有 blocklist 时，任何租户 id
 * 都能起一套自己的配置，配额形同虚设。
 *
 * <p>按租户覆盖：{@code graph.tenant.tenants.<tenantId>} 下的 quota/blocklist 覆盖全局默认，
 * 未写的字段沿用全局值（字段级合并）。这里与场景配置的"整份替换"不同是刻意的——
 * 场景配置是完整业务定义，部分继承会让"当前生效的是哪份文件"变得没有答案；
 * 而配额是四个独立数值，要求每个租户重复写全四个才能改一个，等于把配置错误写进流程。
 */
@ConfigurationProperties(prefix = "graph.tenant")
public class TenantProperties {

    /**
     * 事件速率的计数语义：{@code local}（默认，进程内窗口）或 {@code redis}（共享计数）。
     *
     * <p>放在 tenant 下而不是 quota 下：它不是配额数值，而是「这个数值由谁统计」。
     * 混进 quota 会让人以为它也能按租户覆盖，而计数实现在整个进程里只能有一个。
     */
    private String rateLimitMode = "local";

    public String getRateLimitMode() {
        return rateLimitMode;
    }

    public void setRateLimitMode(String rateLimitMode) {
        this.rateLimitMode = rateLimitMode == null || rateLimitMode.isBlank() ? "local" : rateLimitMode.trim();
    }

    private final Quota quota = new Quota();
    private final Allowlist allowlist = new Allowlist();
    private final Blocklist blocklist = new Blocklist();
    /** 按租户覆盖；key 为租户 id。 */
    private final Map<String, TenantOverride> tenants = new LinkedHashMap<>();

    public Quota getQuota() {
        return quota;
    }

    public Allowlist getAllowlist() {
        return allowlist;
    }

    public Blocklist getBlocklist() {
        return blocklist;
    }

    public Map<String, TenantOverride> getTenants() {
        return tenants;
    }

    /** 某租户生效的配额：全局默认 + 该租户覆盖。 */
    public Quota quotaFor(String tenantId) {
        Quota base = quota;
        TenantOverride override = tenantId == null ? null : tenants.get(tenantId);
        if (override == null || override.getQuota() == null) {
            return base;
        }
        Quota merged = new Quota();
        Quota patch = override.getQuota();
        merged.setMaxScenes(patch.getMaxScenes() == null ? base.getMaxScenes() : patch.getMaxScenes());
        merged.setMaxNodes(patch.getMaxNodes() == null ? base.getMaxNodes() : patch.getMaxNodes());
        merged.setMaxEventsPerMin(patch.getMaxEventsPerMin() == null
                ? base.getMaxEventsPerMin() : patch.getMaxEventsPerMin());
        merged.setMaxLimit(patch.getMaxLimit() == null ? base.getMaxLimit() : patch.getMaxLimit());
        merged.setMaxTasks(patch.getMaxTasks() == null ? base.getMaxTasks() : patch.getMaxTasks());
        return merged;
    }

    /** 某租户生效的黑名单：全局 + 该租户追加（并集，不做替换）。 */
    public Blocklist blocklistFor(String tenantId) {
        TenantOverride override = tenantId == null ? null : tenants.get(tenantId);
        if (override == null || override.getBlocklist() == null) {
            return blocklist;
        }
        Blocklist merged = new Blocklist();
        merged.setSceneIds(union(blocklist.getSceneIds(), override.getBlocklist().getSceneIds()));
        merged.setIps(union(blocklist.getIps(), override.getBlocklist().getIps()));
        return merged;
    }

    /** 并集而不是覆盖：全局熔断是平台级动作，租户配置不该能把它解除。 */
    private static List<String> union(List<String> base, List<String> extra) {
        List<String> out = new ArrayList<>(base == null ? List.of() : base);
        if (extra != null) {
            for (String item : extra) {
                if (!out.contains(item)) {
                    out.add(item);
                }
            }
        }
        return out;
    }

    /** 配额数值。用包装类型：null 表示"该租户没覆盖这一项"，与 0 区分开。 */
    public static class Quota {
        /** 单租户最多几个场景；超限加载期拒绝，旧版本继续服务。 */
        private Integer maxScenes = 8;
        /** 单租户图节点上限；写入拒绝。 */
        private Integer maxNodes = 50000;
        /** 单租户每分钟事件数上限；超限限流。 */
        private Integer maxEventsPerMin = 6000;
        /** 单次查询 limit 上限；超限收敛不拒绝。 */
        private Integer maxLimit = 500;
        /** 单租户同时挂着的任务数上限（接单场景）；超限拒绝发布。 */
        private Integer maxTasks = 2000;

        public Integer getMaxTasks() {
            return maxTasks;
        }

        public void setMaxTasks(Integer maxTasks) {
            this.maxTasks = maxTasks;
        }

        public Integer getMaxScenes() {
            return maxScenes;
        }

        public void setMaxScenes(Integer maxScenes) {
            this.maxScenes = maxScenes;
        }

        public Integer getMaxNodes() {
            return maxNodes;
        }

        public void setMaxNodes(Integer maxNodes) {
            this.maxNodes = maxNodes;
        }

        public Integer getMaxEventsPerMin() {
            return maxEventsPerMin;
        }

        public void setMaxEventsPerMin(Integer maxEventsPerMin) {
            this.maxEventsPerMin = maxEventsPerMin;
        }

        public Integer getMaxLimit() {
            return maxLimit;
        }

        public void setMaxLimit(Integer maxLimit) {
            this.maxLimit = maxLimit;
        }
    }

    /** 部署期准入名单。空列表表示不启用，名单非空时名单外租户一律拒绝。 */
    public static class Allowlist {
        private List<String> tenantIds = new ArrayList<>();

        public List<String> getTenantIds() {
            return tenantIds;
        }

        public void setTenantIds(List<String> tenantIds) {
            this.tenantIds = clean(tenantIds);
        }
    }

    /**
     * 去掉空白项。
     *
     * <p>环境变量未设时 YAML 里是空串，绑定成集合可能是 {@code [""]}——那样"名单非空"
     * 就成立了，而唯一成员是空租户，结果是所有真实租户全被拒。这类配置空值必须收敛成空集合。
     */
    private static List<String> clean(List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                out.add(item.trim());
            }
        }
        return out;
    }

    /** 运行期熔断名单。 */
    public static class Blocklist {
        private List<String> sceneIds = new ArrayList<>();
        private List<String> ips = new ArrayList<>();

        public List<String> getSceneIds() {
            return sceneIds;
        }

        public void setSceneIds(List<String> sceneIds) {
            this.sceneIds = clean(sceneIds);
        }

        public List<String> getIps() {
            return ips;
        }

        public void setIps(List<String> ips) {
            this.ips = clean(ips);
        }
    }

    /** 单租户覆盖项。字段全为 null 表示该租户没有任何覆盖。 */
    public static class TenantOverride {
        private Quota quota;
        private Blocklist blocklist;

        public Quota getQuota() {
            return quota;
        }

        public void setQuota(Quota quota) {
            this.quota = quota;
        }

        public Blocklist getBlocklist() {
            return blocklist;
        }

        public void setBlocklist(Blocklist blocklist) {
            this.blocklist = blocklist;
        }
    }
}
