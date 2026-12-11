package com.campus.analytics.client;

import com.campus.analytics.config.AnalyticsProperties;
import com.campus.common.constant.HeaderNames;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 上游只读调用封装。
 *
 * <p>为什么不用 Feign：本项目 10 个服务里只有本服务需要「三路并行 + 单路超时 + 失败降级」，
 * 引入 openfeign 会额外拉起一整套客户端负载均衡配置，而这里只需要一个带超时的 HTTP GET。
 * 用 JDK 自带 HttpClient 足够，也少一层需要排查的组件。
 *
 * <p>约束：本服务是只读聚合方，所有请求都是 GET，不写任何上游数据（架构 §2.2 中 analytics 的 Out 边界）。
 */
@Component
public class UpstreamClient {

    private static final Logger log = LoggerFactory.getLogger(UpstreamClient.class);

    private final AnalyticsProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public UpstreamClient(AnalyticsProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(300, props.getUpstreamTimeoutMs() / 2)))
                .build();
    }

    /** 当前请求所属场景；无 web 上下文（定时任务）时返回空串，由下游回落默认。 */
    private static String currentSceneOrEmpty() {
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes s) {
                String v = s.getRequest().getHeader(HeaderNames.USER_SCENE_ID);
                return v == null ? "" : v;
            }
        } catch (Throwable ignored) {
            // 无请求上下文
        }
        return "";
    }

    /**
     * 发起一次 GET，返回 data 节点；失败返回 null 由调用方决定降级策略。
     * 不抛异常是刻意的：大屏任一上游挂掉不应该让整屏白屏。
     */
    public JsonNode getData(String baseUrl, String path) {
        return getData(baseUrl, path, null);
    }

    /**
     * 发起一次 GET 并带上场景上下文。
     *
     * @param sceneId 调用方所属场景；null/空表示不声明（下游回落默认）。
     *                必须由主线程取好再传入——本方法常在线程池里执行，
     *                那里读不到 RequestContextHolder。
     */
    public JsonNode getData(String baseUrl, String path, String sceneId) {
        return getData(baseUrl, path, sceneId, props.getUpstreamTimeoutMs());
    }

    /**
     * 带自定义超时的版本。
     *
     * <h3>为什么需要</h3>
     * 全局上游超时是 1200ms —— 对「取个计数」够用，对 node-catalog 不够：
     * 它要把一个场景的全部节点按标签 count 一遍，企业图 500 节点实测超过 1200ms，
     * 结果是 nodeCatalog 恒为 fallback、企业大屏「员工总数」显示「—」。
     * 而医院图 300 节点刚好卡在阈值内，所以只有企业丢数据——这种「只有一个场景坏」
     * 的现象最容易被当成数据问题。
     *
     * @param timeoutMs 本次请求的超时；<=0 时用配置值
     */
    public JsonNode getData(String baseUrl, String path, String sceneId, int timeoutMs) {
        String url = baseUrl + path;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(timeoutMs > 0 ? timeoutMs : props.getUpstreamTimeoutMs()))
                    .header("Accept", "application/json")
                    /* 服务间调用要带身份头。
                     * user-service 的 /api/users/students 挂着 @PreAuthorize('user:student:list')，
                     * 只带 Accept 会被 401 拒掉 → ScreenAggregator 拿到 null →
                     * 大屏 sources.user 恒为 fallback、KPI 全 "-"。
                     * 这正是「接口探活 200 但大屏显示降级」的原因：探活打的是别的路径。
                     *
                     * 用服务身份而不是伪造某个用户的身份：聚合查询是系统行为，
                     * 不代表任何具体用户的权限范围。scope=ALL 表示跨租户聚合。 */
                    .header(HeaderNames.USER_ID, "0")
                    .header(HeaderNames.USER_ACCOUNT, "system:analytics")
                    .header(HeaderNames.USER_NAME, "analytics-service")
                    .header(HeaderNames.USER_ROLES, "ADMIN")
                    .header(HeaderNames.USER_SCOPE, "ALL")
                    .header(HeaderNames.USER_PERMS, "user:student:list,data:overview,realtime:warning:list")
                    /* 场景头必须透传，否则下游按默认场景（campus）取数。
                     *
                     * 分库后这不再是「数据稍微不准」而是「直接查空」：
                     * graph 的 node-catalog 走路由数据源，不带场景头就查校园库，
                     * 而医院场景要的 Patient 计数在那个库里根本不存在——
                     * 大屏 KPI 恒为 "-"，分布项为 0，看的人会以为数据丢了。
                     *
                     * 取当前请求的场景，没有则留空（下游回落默认）。 */
                    .header(HeaderNames.USER_SCENE_ID, sceneId == null ? "" : sceneId)
                    .GET()
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                log.warn("upstream {} returned {}", url, resp.statusCode());
                return null;
            }
            JsonNode root = mapper.readTree(resp.body());
            int code = root.path("code").asInt(-1);
            if (code != 0) {
                log.warn("upstream {} biz code {}", url, code);
                return null;
            }
            return root.path("data");
        } catch (Exception e) {
            // 超时/连接拒绝都走这里；只记一行，避免三路并发失败时刷屏
            log.warn("upstream {} failed: {}", url, e.toString());
            return null;
        }
    }
}
