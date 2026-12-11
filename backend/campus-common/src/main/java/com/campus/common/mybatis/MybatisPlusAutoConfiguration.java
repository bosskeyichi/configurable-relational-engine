package com.campus.common.mybatis;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * MyBatis-Plus 分页插件。
 *
 * <p>为什么必须显式注册：MyBatis-Plus 的 {@code selectPage} 只有在拦截器链里
 * 存在 {@link PaginationInnerInterceptor} 时才会先跑一次 count 查询再改写 SQL 加 LIMIT。
 * 没有这个插件，{@code selectPage} 退化成普通查询——记录能查出来，但
 * {@code IPage.getTotal()} 恒为 0。
 *
 * <p>这不是假设：实测 {@code GET /api/users/students?page=1&size=1} 返回
 * {@code records} 有数据而 {@code total=0}，导致大屏 KPI「学生总数」显示 0，
 * 分页组件也永远只有 1 页。整个仓库此前没有任何地方注册过这个拦截器。
 *
 * <p>放在 campus-common 并做成自动配置，是为了让所有依赖 MyBatis-Plus 的服务
 * （auth / user / data / ai）一次生效，而不是每个服务各写一份、漏一个就再踩一次。
 *
 * <p>{@code @ConditionalOnMissingBean} 保留覆盖能力：某个服务若要自定义拦截器链
 * （例如加多租户或防全表更新插件），自己声明一个 {@code MybatisPlusInterceptor} 即可，
 * 这里的默认配置会让位。
 */
@AutoConfiguration
@ConditionalOnClass(MybatisPlusInterceptor.class)
public class MybatisPlusAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(MybatisPlusInterceptor.class)
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        // PostgreSQL：分页方言必须指定，否则插件按默认 MySQL 方言拼 LIMIT 语法
        PaginationInnerInterceptor pagination = new PaginationInnerInterceptor(DbType.POSTGRE_SQL);
        // 单页上限：防止 size=999999 这类请求把整表拉进内存
        pagination.setMaxLimit(500L);
        // 页码超出总页数时回到第一页，而不是返回空列表——
        // 前端删完最后一页的数据后停在越界页码，空列表会让人以为数据没了
        pagination.setOverflow(true);
        interceptor.addInnerInterceptor(pagination);
        return interceptor;
    }
}
