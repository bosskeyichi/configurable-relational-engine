package com.campus.user.config;

import com.campus.common.auth.UserPrincipal;
import com.campus.common.web.TeachingScopeResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Set;

/**
 * 教师授课范围解析器（契约 §2.7 所需）。
 *
 * <p>T4a 阶段授课关系由 data-service（T4b）产出，尚未交付；此处返回 {@code null} 表示不做授课集合过滤，
 * 由院系范围（COLLEGE）兜底，属已知放宽项，已在 services/README.md 记为 RISK-SCOPE-01，T5 联调时必须收敛。
 */
@Configuration
public class TeachingScopeConfig {

    @Bean
    public TeachingScopeResolver teachingScopeResolver() {
        return principal -> (Set<Long>) null;
    }
}
