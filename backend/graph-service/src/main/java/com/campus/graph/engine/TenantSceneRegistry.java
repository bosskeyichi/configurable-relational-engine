package com.campus.graph.engine;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按租户分片的场景注册表。
 *
 * <p>为什么需要这一层：{@link SceneRegistry} 自身只持有"一个租户的当前场景"，
 * 但进程内是共享实例的。如果全进程只有一个注册表，A 租户切场景会把 B 租户的请求
 * 一起改口径——这类串扰不会报错，只会让两个客户的图用别人的类型定义解释。
 * 分片的粒度就定在租户：一个租户一个注册表，互不可见。
 *
 * <p>懒建而不是启动期全建：租户是部署维度，启动时把所有租户的场景全部解析进内存
 * 会让启动时间与租户数成正比，而多数租户只会用默认场景。第一次被访问时才建，
 * 建的时候就把默认场景加载好——不存在"半初始化"的注册表被别处读到。
 *
 * <p>并发：{@code computeIfAbsent} 保证同一租户只建一次；不同租户互不阻塞。
 * 建表动作（含 initialize 的配置解析）在 map 的分段锁内执行，属于初始化成本，
 * 不在高频路径上。
 */
public class TenantSceneRegistry {

    private final SceneConfigLoader loader;
    private final String startupSceneId;
    private final Map<String, SceneRegistry> byTenant = new ConcurrentHashMap<>();
    /**
     * 清图钩子：跨场景热切换时清掉旧场景节点。
     *
     * <p>放在这里而不是 SceneRegistry 构造参数里，是因为 SceneRegistry 由
     * computeIfAbsent 惰性创建，构造参数一旦变化，已建立的注册表不会跟着更新。
     * 用 setter 注入可以在启动装配完成后统一设上，对已建与后建的注册表都生效。
     */
    private java.util.function.Consumer<java.util.Collection<String>> purgeHook;

    /**
     * @param loader         每个租户共用同一个加载器：租户只影响目录解析，不影响加载逻辑
     * @param startupSceneId 新租户注册表初始化时加载的场景
     */
    public TenantSceneRegistry(SceneConfigLoader loader, String startupSceneId) {
        if (loader == null) {
            throw new IllegalArgumentException("场景加载器不能为空");
        }
        this.loader = loader;
        this.startupSceneId = startupSceneId == null || startupSceneId.isBlank() ? "campus" : startupSceneId;
    }

    /**
     * 取某租户的注册表，没有就建。
     *
     * <p>租户 id 非法时直接拒绝而不是回落到 default：把写错的租户静默当默认租户，
     * 等于让一次配置错误变成"数据写进了别的租户"。
     */
    public SceneRegistry forTenant(String tenantId) {
        String tenant = tenantId == null || tenantId.isBlank() ? TenantContext.DEFAULT : tenantId.trim();
        if (!TenantContext.isValid(tenant)) {
            throw new IllegalArgumentException("租户 id 非法：" + tenantId);
        }
        return byTenant.computeIfAbsent(tenant, t -> {
            SceneRegistry registry = new SceneRegistry(t, loader);
            if (purgeHook != null) {
                registry.setPurgeHook(purgeHook);
            }
            registry.initialize(startupSceneId);
            return registry;
        });
    }

    /**
     * 装配清图钩子。生产环境传入「按 graphLabel 清图」的实现；
     * 对已经建立注册表的租户一并补设，避免启动期访问过的租户漏掉。
     */
    public void setPurgeHook(java.util.function.Consumer<java.util.Collection<String>> hook) {
        this.purgeHook = hook;
        byTenant.values().forEach(r -> r.setPurgeHook(hook));
    }

    /** 当前请求租户的注册表；启动期没有请求头时按 default，与改造前一致。 */
    public SceneRegistry current() {
        return forTenant(TenantContext.currentOrDefault());
    }

    /** 已建立注册表的租户集合，供运维排查"到底有多少租户被访问过"。 */
    public Set<String> tenants() {
        return Set.copyOf(byTenant.keySet());
    }

    /** 加载器，装配点与测试取用。 */
    public SceneConfigLoader loader() {
        return loader;
    }
}
