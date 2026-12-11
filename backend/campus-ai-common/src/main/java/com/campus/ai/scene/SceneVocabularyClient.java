package com.campus.ai.scene;

import com.campus.ai.config.AiProperties;
import com.campus.common.scene.SceneConfigFetcher;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 拉取 {@code GET /api/graph/scene/model} 并转成 {@link SceneVocabulary}。
 *
 * <h3>为什么同步拉而不是启动时预加载</h3>
 * 场景可以热切换（{@code SceneController} 的职责），预加载意味着切换后本服务的术语表一直停在旧版本，
 * 而"提示词里的术语和图上实际标签不一致"没有任何报错，只会让人看见模型用旧词解释新数据。
 * 每次调用拉一次，代价是一次本地 HTTP（同机 <5ms），换的是口径永远与图服务同步。
 *
 * <h3>为什么失败只降级不抛</h3>
 * 图服务未起、超时、返回 500 都不该让 NL2SQL 不可用——提示词少一段术语表，
 * 比整个 AI 能力挂掉轻得多。但降级必须可见：{@link SceneVocabulary#degraded()} 会进响应体。
 *
 * <h3>为什么缓存一小段时间</h3>
 * NL2SQL 是低频调用（网关 5 QPS/用户），但每次多一跳 HTTP 没有收益。缓存 30 秒是折中：
 * 热切换最多晚 30 秒生效，而同一批问句不会重复打图服务。缓存里<b>同时缓存失败结果</b>——
 * 图服务挂掉时不能让每个请求都去等一次超时，那是把"降级"变成"变慢"。
 */
@Component
public class SceneVocabularyClient {

    private static final Logger log = LoggerFactory.getLogger(SceneVocabularyClient.class);

    /** 场景模型接口路径（契约 §4.16 / 第九轮候选10）。 */
    public static final String PATH_MODEL = "/api/graph/scene/model";
    /** 只取三段，服务端按字段裁剪，减少传输。 */
    private static final String FIELDS = "metrics,rules,terminology";
    /** 缓存时长。热切换最多晚这么久生效。 */
    static final long CACHE_MILLIS = 30_000L;

    private final AiProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final Duration timeout;

    /**
     * 刷新链路复用 campus-common 的 {@link SceneConfigFetcher}：拉取、解析、缓存、
     * 失败降级、并发单飞都在那里，本服务只做「快照 → 本服务词汇表」的映射。
     *
     * <p>本次之前这里是各服务自己实现的一份：失败回落基线、无并发保护。
     * 回落基线会把「图服务暂时连不上」放大成「所有术语都没了」，
     * 而正确的做法是沿用上一次成功的配置并标 stale。
     */
    private final com.campus.common.scene.SceneConfigFetcher fetcher;

    /**
     * 容器装配入口。
     *
     * <p>必须显式标 {@code @Autowired}：本类有两个构造器，Spring 不猜"哪个是注入用的"，
     * 会直接报 {@code No default constructor found} 让服务起不来。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public SceneVocabularyClient(AiProperties props, ObjectMapper mapper) {
        this(props, mapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                Duration.ofMillis(1200));
    }

    /** 用外部注入的 fetcher 装配（测试与自定义缓存时长）。 */
    public SceneVocabularyClient(AiProperties props, SceneConfigFetcher fetcher) {
        this.props = props;
        this.mapper = new ObjectMapper();
        this.http = null;
        this.timeout = Duration.ZERO;
        this.fetcher = fetcher;
    }

    /**
     * 供测试注入短超时与自定义传输。
     *
     * <p>为什么超时这么短：这是提示词增强，不是关键路径。等 5 秒换一段术语表，
     * 用户感知到的是"AI 很慢"，而收益只是措辞更准。宁可降级。
     */
    public SceneVocabularyClient(AiProperties props, ObjectMapper mapper, HttpClient http, Duration timeout) {
        this.props = props;
        this.mapper = mapper;
        this.http = http;
        this.timeout = timeout;
        this.fetcher = new SceneConfigFetcher(props.getGraphBaseUrl(), FIELDS, mapper, http, timeout,
                CACHE_MILLIS);
    }

    /**
     * 取当前场景词汇表；任何失败都不抛异常。
     *
     * <p>刷新失败时沿用上一次成功的配置并标 {@code degraded=true} + 原因，
     * 只有「从未成功取到过」才回落基线。这一条与任务要求一致：
     * 刷新失败降级用旧配置并告警。
     */
    public SceneVocabulary current() {
        return toVocabulary(fetcher.current());
    }

    /**
     * 按「请求者所属场景」取词汇表。
     *
     * <p>{@link #current()} 只认全局激活场景。企业账号问「各部门员工人数」时，
     * 提示词里的域说明与视图清单仍是校园那一份，模型于是拿学生宽表的 dept_name
     * 回答，答案是「院系2」——数字对、维度是别人的。
     *
     * <p>无 web 上下文（定时任务、单测）时回落到 {@link #current()}。
     */
    public SceneVocabulary currentForRequest() {
        String scene = boundSceneId();
        return scene == null ? current() : toVocabulary(fetcher.currentForScene(scene));
    }

    /** 网关注入的账号场景；管理员/离线任务返回 null（跟随全局）。 */
    private String boundSceneId() {
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes s) {
                String v = s.getRequest().getHeader("X-User-Scene");
                return v == null || v.isBlank() ? null : v;
            }
        } catch (Throwable ignored) {
            // 无 web 上下文
        }
        return null;
    }

    /** 强制刷新，绕过缓存（管理端改完配置要立即生效时用）。 */
    public SceneVocabulary refresh() {
        return toVocabulary(fetcher.refreshAndGet());
    }

    /** 清缓存，供测试与"改完配置立即生效"的运维动作使用。 */
    public void invalidate() {
        fetcher.invalidate();
    }

    /** 刷新次数，供监控与冒烟断言。 */
    public long refreshCount() {
        return fetcher.refreshCount();
    }

    /** 失败次数，供监控与冒烟断言。 */
    public long failureCount() {
        return fetcher.failureCount();
    }

    /**
     * 共享快照 → 本服务词汇表。
     *
     * <p>为什么要转换而不是直接用共享类型：本服务的 {@link SceneVocabulary} 已经带着
     * 提示词渲染方法（terminologyHint/ruleHint/metricHint），那些是 AI 专属逻辑，
     * 不该塞进公共库让九个服务都背着。共享库只承载数据形状。
     */
    SceneVocabulary toVocabulary(com.campus.common.scene.SceneSnapshot snapshot) {
        Map<String, SceneVocabulary.Metric> metrics = new LinkedHashMap<>();
        snapshot.metrics().forEach((k, m) -> metrics.put(k,
                new SceneVocabulary.Metric(m.key(), m.label(), m.kind(), m.weight(), m.inputs())));
        Map<String, SceneVocabulary.Rule> rules = new LinkedHashMap<>();
        snapshot.rules().forEach((k, r) ->
                rules.put(k, new SceneVocabulary.Rule(r.key(), r.label(), r.severity())));
        String reason = snapshot.degradeReason();
        if (snapshot.stale()) {
            // stale 与 degraded 分开表达：这里合成为一句话，让读日志的人知道是「断了」而不是「没接上」
            reason = "沿用上次成功配置（刷新失败：" + (reason == null ? "未知原因" : reason) + "）";
        }
        return new SceneVocabulary(snapshot.sceneId(), snapshot.name(), snapshot.version(),
                snapshot.degraded(), reason, metrics, rules, snapshot.terminology());
    }

}
