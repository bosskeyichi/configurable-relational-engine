package com.campus.analytics.config;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

/**
 * 归因只读连接的场景路由。
 *
 * <h3>为什么包一层类，而不是直接注入 {@code Map<String, JdbcTemplate>}</h3>
 * Spring 对集合类型的注入有特殊处理：即使加了 {@code @Qualifier}，容器仍会尝试
 * 把同类型的所有 bean 收集成集合。项目里除了这三条归因连接还有别处声明
 * JdbcTemplate（导出、报表），直接注入 Map 会在启动期报 bean 数量不匹配。
 *
 * <p>用一个具体类型接收，注入语义就回到「按名字找一个 bean」，不再有歧义。
 */
public class AttributionJdbcRouter {

    private final Map<String, JdbcTemplate> templates;

    public AttributionJdbcRouter(Map<String, JdbcTemplate> templates) {
        this.templates = templates;
    }

    /** 按场景取连接；未知场景回落 campus，保证接口不会因为一个拼错的场景名 500。 */
    public JdbcTemplate forScene(String scene) {
        String key = scene == null || scene.isBlank()
                ? "campus" : scene.trim().toLowerCase(java.util.Locale.ROOT);
        JdbcTemplate t = templates.get(key);
        return t != null ? t : templates.get("campus");
    }

    /** 便于诊断与测试：是否真的配了三套。 */
    public int size() {
        return templates.size();
    }
}
