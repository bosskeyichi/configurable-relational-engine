package com.campus.notify.config;

import java.util.List;

/**
 * WebSocket 握手来源判定。
 *
 * <p>为什么单独成类：允许来源从配置文件搬到了环境变量，但"配置为空时该怎么办"是策略问题，
 * 必须能被单测直接钉住，而不是靠 Spring 内部某个默认值碰巧成立。
 *
 * <p>空配置的语义是<b>只允许同源与无 Origin 的客户端</b>：浏览器发起 WebSocket 握手一定会带
 * Origin，因此空配置下浏览器连接会被拒，服务端日志会明确指出缺哪个环境变量。
 * 这与 notify.jwt.secret 不给默认值的口径一致——宁可启动后连不上并暴露配置缺失，
 * 也不要留一份"看起来能用"的本机地址清单，让部署到局域网/域名后才发现白名单是错的。
 */
public final class WsOriginPolicy {

    /** 配置缺失时在拒绝日志里点名的环境变量。 */
    public static final String ENV_NAME = "NOTIFY_WS_ALLOWED_ORIGINS";

    /*
     * 为什么不用 AntPathMatcher 直接匹配 Origin：
     * 它把 "://" 当路径分隔符处理，而 Origin 是 scheme://host:port 这种完整 URL。
     * 实测 http://127.0.0.1:5173 配进去、同一个 Origin 发起握手仍被拒——
     * 那不是配置没读到，是匹配器把冒号与斜杠当路径层级切了。
     *
     * 这里改成两级：先精确相等（绝大多数部署就是写死一个域名），
     * 再对含 * 的条目走 Spring 的 OriginPattern（它专为 Origin 设计，支持 https://*.example.com）。
     */
    private final List<String> patterns;

    public WsOriginPolicy(List<String> patterns) {
        this.patterns = patterns == null ? List.of() : patterns.stream()
                .filter(p -> p != null && !p.isBlank())
                .map(String::trim)
                .toList();
    }

    public List<String> getPatterns() {
        return patterns;
    }

    /**
     * @param origin 握手请求的 Origin 头，可为 null（非浏览器客户端、同源请求不带该头）
     * @return 是否放行
     */
    public boolean isAllowed(String origin) {
        if (origin == null || origin.isBlank()) {
            // 没有 Origin 的客户端不可能是"别的网页冒用用户令牌"，浏览器必然带这个头
            return true;
        }
        if (patterns.isEmpty()) {
            return false;
        }
        for (String pattern : patterns) {
            if ("*".equals(pattern) || pattern.equals(origin)) {
                return true;
            }
            if (pattern.indexOf('*') >= 0 && matchesWildcard(pattern, origin)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 含通配的条目按 Origin 语义匹配（如 https://*.example.com）。
     *
     * <p>为什么不用 AntPathMatcher：它把 "://" 当路径分隔符，对完整 Origin 会误判。
     * 也不用 Spring 的 OriginPattern：该类在 spring-web 6.1 里不存在（实测 javap 找不到），
     * 引它会让整个服务编译不过。这里只做一件事——把 * 转成正则的 .*，其余字符转义后整体匹配。
     * 够用且可测：通配只出现在主机段，不做路径层级的模糊匹配。
     */
    private static boolean matchesWildcard(String pattern, String origin) {
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '*') {
                regex.append(".*");
            } else {
                regex.append(java.util.regex.Pattern.quote(String.valueOf(c)));
            }
        }
        return origin.matches(regex.toString());
    }

    /** 配置为空时给出可操作的提示，避免只留一句"握手被拒"。 */
    public String describeDenial(String origin) {
        if (patterns.isEmpty()) {
            return "WebSocket 握手被拒：未配置允许来源，请设置环境变量 " + ENV_NAME
                    + "（逗号分隔的完整 Origin，例如 https://your-host:5173） origin=" + origin;
        }
        return "WebSocket 握手被拒：来源不在允许清单内 origin=" + origin + " 允许=" + patterns;
    }
}
