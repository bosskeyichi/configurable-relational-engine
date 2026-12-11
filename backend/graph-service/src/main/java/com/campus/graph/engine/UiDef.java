package com.campus.graph.engine;

import java.util.List;
import java.util.Map;

/**
 * 场景的界面声明：这个业务域在界面上长什么样。
 *
 * <p>为什么需要它：同一个引擎承载校园、企业、医院三种业务，
 * 但「学生端」在企业里叫「员工端」、「我的画像」在医院里没有意义。
 * 把这些差异写进前端 if-else 会越写越乱，写在场景配置里则是数据驱动。
 *
 * <p>没有配置时 {@link #empty()} 返回一个中性声明：不改称谓、不限制页面。
 * 这样存量场景（service-dispatch 等）不需要补配置也不会变样。
 *
 * @param personaLabel 普通用户视角的名称，如「学生端」「员工端」「医护端」
 * @param personaMe    该视角下「本人」页面的名称，如「我的画像」「我的档案」
 * @param personaPeer  同类的称呼，如「同学」「同事」
 * @param nav          本场景启用的页面 key 列表；空表示不限制
 * @param labels       页面 key 到本场景标题的映射
 * @param capabilities 本业务域能回答的业务问题清单，行业方案页据此展示「本场景能力」
 */
public record UiDef(String personaLabel, String personaMe, String personaPeer,
                    List<String> nav, Map<String, String> labels, List<String> capabilities) {

    public UiDef {
        nav = nav == null ? List.of() : List.copyOf(nav);
        labels = labels == null ? Map.of() : Map.copyOf(labels);
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
    }

    /**
     * 兼容旧构造：不带 capabilities。
     *
     * <p>保留三参数版本会让调用方在「少传一个字段」时不报错而是静默拿到空清单——
     * 那正是行业方案页退化成兜底文案的原因。这里只保留显式五参构造，
     * 逼调用方决定 capabilities 传什么；空清单要写成 {@code List.of()}。
     */
    public UiDef(String personaLabel, String personaMe, String personaPeer,
                 List<String> nav, Map<String, String> labels) {
        this(personaLabel, personaMe, personaPeer, nav, labels, List.of());
    }

    /** 中性声明：不裁剪页面、不改称谓。存量场景用这个，行为与加 ui 之前一致。 */
    public static UiDef empty() {
        return new UiDef(null, null, null, List.of(), Map.of(), List.of());
    }

    public boolean isEmpty() {
        return nav.isEmpty() && labels.isEmpty() && capabilities.isEmpty()
                && personaLabel == null && personaMe == null && personaPeer == null;
    }

    /** 该页面在本场景是否启用。nav 为空视为不限制，避免漏配导致整站变空。 */
    public boolean allows(String pageKey) {
        return nav.isEmpty() || nav.contains(pageKey);
    }
}
