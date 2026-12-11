package com.campus.graph.domain;

import com.campus.graph.engine.TenantContext;

/**
 * 图 id 的租户前缀。
 *
 * <p>形状（docs/第七轮多租户配置隔离设计.md §1.3）：
 * <pre>
 * default 租户：  S:1
 * 其他租户：      t2|S:1
 * </pre>
 *
 * <p>三个约束：
 * <ol>
 *   <li><b>default 不加前缀</b>。现有数据、单测断言、演示数据都不用动——
 *       不是"加个判断走老路"，而是字面上不产生任何变化；</li>
 *   <li><b>分隔符用竖线不用冒号</b>。冒号已被业务 id 占用（{@code S:1}），
 *       再用一次会让 {@code S:1:2} 的拆法变成歧义；</li>
 *   <li><b>只在 {@link GraphTypeRef} 的实现里加</b>，DAO 不各加一遍。
 *       两处实现迟早跑出两套结果，而这类问题在原地跑的用例里发现不了。</li>
 * </ol>
 */
public final class GraphIds {

    /** 租户与原 id 的分隔符。业务 id 字符集里不出现竖线。 */
    public static final char TENANT_SEPARATOR = '|';

    private GraphIds() {
    }

    /**
     * 给业务级全局 id 加当前租户前缀。
     *
     * <p>未设置上下文时按 default 处理，见 {@link TenantContext#currentOrDefault()}。
     */
    public static String apply(String businessGlobalId) {
        if (businessGlobalId == null) {
            return null;
        }
        String tenant = TenantContext.currentOrDefault();
        if (TenantContext.DEFAULT.equals(tenant)) {
            return businessGlobalId;
        }
        return tenant + TENANT_SEPARATOR + businessGlobalId;
    }

    /** 取图 id 上的租户；不带前缀返回 null（即默认租户）。 */
    public static String tenantOf(String id) {
        if (id == null) {
            return null;
        }
        int bar = id.indexOf(TENANT_SEPARATOR);
        return bar <= 0 ? null : id.substring(0, bar);
    }

    /**
     * 去掉租户前缀，只留业务级全局 id。
     *
     * <p>入参可能带也可能不带前缀：快照与图里的 id 带前缀，
     * 而事件载荷里的业务 id 通常不带——两种都必须能处理。
     */
    public static String stripTenant(String id) {
        if (id == null) {
            return null;
        }
        int bar = id.indexOf(TENANT_SEPARATOR);
        return bar <= 0 ? id : id.substring(bar + 1);
    }

    /**
     * 去租户前缀再取业务主键（去掉 {@code S:} 这类类型前缀）。
     *
     * <p>顺序不能反：先剥标签前缀会把 {@code t2|S:1} 剥成 {@code 1} 之前先撞上竖线，
     * 得到 {@code S:1} 的残片。
     */
    public static String businessIdOf(String id) {
        String rest = stripTenant(id);
        if (rest == null) {
            return null;
        }
        int colon = rest.indexOf(':');
        return colon < 0 ? rest : rest.substring(colon + 1);
    }

    /** 该 id 是否属于指定租户。用于写入与边的跨租户断言。 */
    public static boolean ownedBy(String id, String tenantId) {
        String actual = tenantOf(id);
        if (tenantId == null || TenantContext.DEFAULT.equals(tenantId)) {
            return actual == null;
        }
        return tenantId.equals(actual);
    }
}
