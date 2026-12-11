package com.campus.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 网关鉴权规则（Nacos 配置 {@code campus.gateway.auth-rules}，支持热更新）。
 *
 * <p>匹配顺序：按 {@link Rule#getOrder()} 升序，首个命中生效；未命中走 {@link #defaultRule}。
 */
@ConfigurationProperties(prefix = "campus.gateway.auth-rules")
public class AuthRulesProperties {

    /** 匿名放行的路径前缀（登录/注册/刷新/验证码）。 */
    private List<String> anonymousPaths = new ArrayList<>(List.of(
            "/api/auth/login",
            "/api/auth/register",
            "/api/auth/refresh",
            "/api/auth/captcha"
    ));

    /** 无需登录的基础设施路径。 */
    private List<String> publicPaths = new ArrayList<>(List.of(
            "/actuator/health",
            "/actuator/info",
            // 经 nginx 访问时路径会带 /api 前缀（nginx 把 /api/ 整体反代到网关，
            // 再由 RewritePath 去掉）。只列 /actuator/** 的话，运维探针
            // GET /api/actuator/health 会被鉴权拦成 401，看起来像链路不通。
            "/api/actuator/health",
            "/api/actuator/info",
            "/doc.html",
            "/v3/api-docs",
            "/swagger-ui",
            "/webjars"
    ));

    /**
     * 内部调用令牌（{@code X-Internal-Token} 的期望值），只从环境变量 {@code GRAPH_INTERNAL_TOKEN} 注入。
     *
     * <p>默认空串而不是给一个可用的字面量：空串表示"没配置就一律拒绝"，
     * 把默认值写成真令牌等于把令牌提交进仓库，且运维会误以为不配置也能用。
     */
    private String internalToken = "";

    /** 路径 × 角色白名单规则。 */
    private List<Rule> rules = new ArrayList<>(List.of(
            // order 5 必须排在 /api/admin/** 之前：它比后者更具体，先命中才不会被粗规则抢走
            new Rule("/api/graph/admin/**", List.of(), 5, true),
            // 轨迹重跑（契约 §5.9.1）：写告警仓储的运维动作，与 /api/graph/admin/** 同档。
            // 路径精确到 /rerun，不用通配：这条前缀下再出现登录只读接口就会被一并锁成内部接口。
            new Rule("/api/realtime/trajectory/rerun", List.of(), 6, true),
            // 跨场景只读联合查询（契约 §4.17）：矩阵写的是 ADMIN/TEACHER/COUNSELOR 可跨、STUDENT 不可。
            // order 8 必须排在 /api/graph/** 之前——粗规则是"登录即可"，学生能直接调通，
            // 矩阵就只是文档（t19 交付时的实际状态）。
            //
            // 为什么不用 internalOnly：那是"只认内部令牌"的运维档，而这里 TEACHER/COUNSELOR
            // 是业务角色、要走 JWT。两者不是同一类限制。
            new Rule("/api/graph/cross-scene", List.of("ADMIN", "TEACHER", "COUNSELOR"), 8),
            // 数据概览（契约 §3.1 逐字：ADMIN/TEACHER）。order 9 排在 authenticatedPrefixes 之前。
            // 为什么要网关侧补：data-service 内有 @PreAuthorize('data:overview:read')，L2 会拦，
            // 但 L1 不拦意味着"任何登录用户都能打到 data-service"，纵深只有一层。
            // 网关拒在入口，就不依赖每个服务都记得写 @PreAuthorize。
            new Rule("/api/data/overview", List.of("ADMIN", "TEACHER"), 9),
            // 手动触发湖仓作业（契约 §3.3 逐字：ADMIN，权限点 data:job:trigger）。
            // 会起后台作业，比读接口更需要入口拦截。
            new Rule("/api/data/jobs/**", List.of("ADMIN"), 9),
            // 数据质量报告（契约 §3.4 未标角色）。网关补 ADMIN 的依据不是"治理类应从严重"，
            // 而是：该接口的 L2 权限点 data:quality:read 目前只授予了 ADMIN，
            // L1 补 ADMIN 只是把已有的服务内事实复述一遍，不改变任何现有可达性。
            // 耦合点：若契约将来给 TEACHER 授予该权限点，L1 必须同步放开。
            new Rule("/api/data/quality/**", List.of("ADMIN"), 9),
            // 数据字典（契约 §3.5 未标角色）。同上，data:dict:read 目前只有 ADMIN。
            new Rule("/api/data/dict/**", List.of("ADMIN"), 9),
            // ODS 明细（契约 §3 未逐条列出）。同上，data:ods:read 目前只有 ADMIN。
            new Rule("/api/data/ods/**", List.of("ADMIN"), 9),
            // 模型状态（契约 §6.5 逐字：ADMIN）。ai-service 的 ModelStatusController
            // 没有 @PreAuthorize，L2 这层是空的，网关是唯一防线。
            new Rule("/api/ai/status", List.of("ADMIN"), 9),
            // /api/admin/** 下的管理接口并不都在 auth-service：画像权重属 user-service、预警规则属
            // realtime-service、通知模板属 notification-service（契约 §2.9/§5.7/§7.7）。它们同样是"仅 ADMIN"，
            // 所以这里逐个登记显式理由，只为让"哪条前缀归谁"在配置文件里自解释，权限语义与粗规则一致。
            new Rule("/api/admin/portrait/**", List.of("ADMIN"), 10),
            new Rule("/api/admin/realtime/**", List.of("ADMIN"), 10),
            new Rule("/api/admin/notify/**", List.of("ADMIN"), 10),
            new Rule("/api/admin/**", List.of("ADMIN"), 10),
            new Rule("/api/teacher/**", List.of("TEACHER", "ADMIN"), 20),
            new Rule("/api/counselor/**", List.of("COUNSELOR", "ADMIN"), 30),
            new Rule("/ws/**", List.of(), 40)
    ));

    /** 其余 /api/** 与 /ws/** 只要已登录即可。 */
    private List<String> authenticatedPrefixes = new ArrayList<>(List.of("/api/", "/ws/"));
    // 注："/api/" 这类以斜杠结尾的前缀由 AuthRuleMatcher 按 startsWith 判定（AntPath 无法匹配子树）。

    /** 匿名错误的统一提示开关（防枚举）。 */
    private boolean maskAccountExistence = true;

    public static class Rule {
        private String path;
        private List<String> roles = new ArrayList<>();
        private int order;

        /**
         * 只允许内部调用：命中后不校验 JWT 与角色，改为要求请求头 {@code X-Internal-Token}。
         *
         * <p>为什么不用"空角色列表"表达禁止：{@code /ws/**} 就是空列表，
         * 语义是"登录即可"。同一个空列表不能既表示"登录即可"又表示"禁止"，
         * 必须有一个显式标志，否则读配置的人无法区分这两条规则。
         *
         * <p>缺省 false：Nacos 热更新推下来的旧格式配置没有这个键，
         * 按原语义生效，不会因为字段新增而把既有路径突然锁死。
         */
        private boolean internalOnly;

        public Rule() {
        }

        public Rule(String path, List<String> roles, int order) {
            this(path, roles, order, false);
        }

        public Rule(String path, List<String> roles, int order, boolean internalOnly) {
            this.path = path;
            this.roles = roles;
            this.order = order;
            this.internalOnly = internalOnly;
        }

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }

        public List<String> getRoles() {
            return roles;
        }

        public void setRoles(List<String> roles) {
            this.roles = roles == null ? new ArrayList<>() : roles;
        }

        public int getOrder() {
            return order;
        }

        public void setOrder(int order) {
            this.order = order;
        }

        public boolean isInternalOnly() {
            return internalOnly;
        }

        public void setInternalOnly(boolean internalOnly) {
            this.internalOnly = internalOnly;
        }
    }

    public List<String> getAnonymousPaths() {
        return anonymousPaths;
    }

    public void setAnonymousPaths(List<String> anonymousPaths) {
        this.anonymousPaths = anonymousPaths;
    }

    public List<String> getPublicPaths() {
        return publicPaths;
    }

    public void setPublicPaths(List<String> publicPaths) {
        this.publicPaths = publicPaths;
    }

    /** 内部调用的期望令牌；空串表示未配置，任何内部调用都会被拒。 */
    public String getInternalToken() {
        return internalToken;
    }

    public void setInternalToken(String internalToken) {
        this.internalToken = internalToken == null ? "" : internalToken;
    }

    public List<Rule> getRules() {
        return rules;
    }

    public void setRules(List<Rule> rules) {
        this.rules = rules;
    }

    public List<String> getAuthenticatedPrefixes() {
        return authenticatedPrefixes;
    }

    public void setAuthenticatedPrefixes(List<String> authenticatedPrefixes) {
        this.authenticatedPrefixes = authenticatedPrefixes;
    }

    public boolean isMaskAccountExistence() {
        return maskAccountExistence;
    }

    public void setMaskAccountExistence(boolean maskAccountExistence) {
        this.maskAccountExistence = maskAccountExistence;
    }
}
