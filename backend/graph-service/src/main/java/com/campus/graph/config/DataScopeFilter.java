package com.campus.graph.config;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.domain.GraphIds;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.engine.TenantContext;

/**
 * 数据范围过滤：三个职责，不多做（docs/第七轮多租户配置隔离设计.md §1.4）。
 *
 * <ol>
 *   <li><b>写入前断言</b>：目标 id 必须属于当前租户，否则 40004。挡的是代码 bug，
 *       不是恶意请求——恶意请求已经被 id 前缀隔离挡在外面了；</li>
 *   <li><b>查询条件注入</b>：起始节点 id 由这里补当前租户前缀，
 *       调用方传裸 id 也只会落到本租户；</li>
 *   <li><b>审计条件</b>：审计查询必须带 {@code tenant_id} 条件。</li>
 * </ol>
 *
 * <p><b>不做</b>：不做行级动态 SQL 改写（要解析 SQL，代价与本次隔离强度不匹配），
 * 不做字段级脱敏（那是 {@code Privacy} 的职责，混进来会让两套边界都说不清）。
 */
public final class DataScopeFilter {

    private DataScopeFilter() {
    }

    /**
     * 把调用方给的 id 规范成本租户的图 id。
     *
     * <p>三种入参都要能处理：裸业务主键（{@code 1001}）、业务级全局 id（{@code S:1001}）、
     * 已带租户前缀的 id（{@code t2|S:1001}）。已带其它租户前缀的直接拒绝，
     * 否则一次手误就能读到别人的节点。
     */
    public static String scopedId(GraphTypeRef type, String id) {
        if (id == null) {
            return null;
        }
        String tenant = TenantContext.get();
        String existing = GraphIds.tenantOf(id);
        if (existing != null && !existing.equals(tenant)) {
            throw new BizException(ErrorCode.CROSS_TENANT_WRITE,
                    "id " + id + " 属于租户 " + existing + "，当前租户 " + tenant);
        }
        String bare = GraphIds.stripTenant(id);
        // 已带类型前缀就原样用，否则交给类型补前缀。type.globalId 自己会加租户前缀，
        // 所以这条路径要先剥掉再统一加一次——否则会拼出 t2|t2|S:1。
        String business = bare.contains(":") ? bare : GraphIds.stripTenant(type.globalId(bare));
        return GraphIds.apply(business);
    }

    /**
     * 写入前断言：目标 id 必须属于当前租户。
     *
     * <p>为什么写入要单独断言而不是靠 {@link #scopedId} 兜底：写入时拿到的是已经带前缀的 id
     * （来自事件载荷或上层），此时"帮它补前缀"会把跨租户的 id 当成裸 id 再套一层前缀，
     * 结果是悄悄写出一条谁都不认识的节点。写入路径必须拒绝，不能纠正。
     */
    public static void assertWritable(String id) {
        String tenant = TenantContext.get();
        String owner = GraphIds.tenantOf(id);
        boolean ok = TenantContext.DEFAULT.equals(tenant) ? owner == null : tenant.equals(owner);
        if (!ok) {
            throw new BizException(ErrorCode.CROSS_TENANT_WRITE,
                    "目标 id " + id + " 不属于当前租户 " + tenant);
        }
    }

    /**
     * 写入前的最低成本检查：只看来参自带的租户前缀，不做补前缀。
     *
     * <p>与 {@link #assertWritable} 的分工：这个方法在存储层的写入口调用，
     * 入参可能是裸业务主键（没有前缀，放行）或已带前缀的 id（前缀必须是本租户）。
     * 不带前缀的入参交给 {@code globalId} 补本租户前缀，所以不在这里拒绝。
     */
    public static void assertNotForeign(String id) {
        if (id == null) {
            return;
        }
        String owner = GraphIds.tenantOf(id);
        if (owner == null) {
            return;
        }
        // 存储层用 currentOrDefault：图 id 拼装本来就把"未设置"当默认租户（见 TenantContext），
        // 这里若用严格 get()，所有离线脚本与单测都必须先造一个请求上下文才能写图。
        // 严格校验留给 assertWritable / auditTenant 这类显式的数据范围判定。
        String tenant = TenantContext.currentOrDefault();
        if (!owner.equals(tenant)) {
            throw new BizException(ErrorCode.CROSS_TENANT_WRITE,
                    "id " + id + " 属于租户 " + owner + "，当前租户 " + tenant);
        }
    }

    /**
     * 该图 id 是否属于当前租户。用于快照过滤：图里存的 id 一定带租户前缀
     * （default 除外），按前缀判定既准确又不需要额外查库。
     */
    public static boolean visibleInCurrentTenant(String id) {
        String owner = GraphIds.tenantOf(id);
        String tenant = TenantContext.currentOrDefault();
        return TenantContext.DEFAULT.equals(tenant) ? owner == null : tenant.equals(owner);
    }

    /** 当前租户是否默认租户。默认租户的图 id 不带前缀。 */
    public static boolean isDefaultTenant() {
        return TenantContext.DEFAULT.equals(TenantContext.currentOrDefault());
    }

    /** 当前租户的 id 前缀（含分隔符）；默认租户返回空串，只能用于"非空才拼"的场景。 */
    public static String tenantPrefix() {
        String tenant = TenantContext.currentOrDefault();
        return TenantContext.DEFAULT.equals(tenant) ? ""
                : tenant + com.campus.graph.domain.GraphIds.TENANT_SEPARATOR;
    }

    /** 边的两端必须同租户，否则拒绝。 */
    public static void assertSameTenant(String fromId, String toId) {
        assertWritable(fromId);
        assertWritable(toId);
    }

    /**
     * 审计查询的租户条件。管理员接口也走这里，跨租户入口要显式声明（设计 §3.3），
     * 不能靠"忘了加条件"这种默认行为。
     *
     * @param explicitTenant 显式跨租户查询时传入目标租户，普通请求传 null
     */
    public static String auditTenant(String explicitTenant) {
        String tenant = TenantContext.get();
        if (explicitTenant == null || explicitTenant.isBlank()) {
            return tenant;
        }
        if (!TenantContext.DEFAULT.equals(tenant) && !tenant.equals(explicitTenant)) {
            throw new BizException(ErrorCode.NO_PERMISSION,
                    "非默认租户不能指定其它租户查询：" + explicitTenant);
        }
        return explicitTenant;
    }
}
