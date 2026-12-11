package com.campus.analytics.service;

import com.campus.analytics.config.AnalyticsProperties;
import com.campus.common.scene.SceneConfigFetcher;
import com.campus.common.scene.SceneSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * 术语表与指标展示名（第九轮候选10 的服务3）。
 *
 * <h3>本服务需要什么</h3>
 * 只需要展示口径：术语（student → 学生、dept → 院系）与指标名。
 * 判定参数、画像权重、预警阈值都与本服务无关——大屏和报表只负责把数字摆出来。
 *
 * <h3>为什么不把术语直接拼进文案</h3>
 * 现在 {@code StatService} 的指标名是接口路径里的 kebab-case 串（{@code student-growth}），
 * 前端要自己维护一份「这个串叫什么中文」。九个服务各自维护一份，就是九份会漂移的映射。
 * 术语表收敛到场景配置后，前端与报表取同一个名字。
 *
 * <h3>降级</h3>
 * 配置不可用时返回原 key（不是空串）：图表标题显示 {@code student-growth} 很丑但可读，
 * 显示空白会让人以为接口坏了。同时 {@code source=key} 标明这次没有拿到配置。
 */
@Service
public class SceneTerminologyService {

    private static final Logger log = LoggerFactory.getLogger(SceneTerminologyService.class);

    /** 展示名来源标识，进出参让调用方知道这个名字是哪来的。 */
    public static final String SOURCE_SCENE = "scene";
    public static final String SOURCE_KEY = "key";

    private final SceneConfigFetcher fetcher;

    /**
     * 容器装配入口。
     *
     * <p>必须显式标 {@code @Autowired}：本类有两个构造器，Spring 不猜「哪个是注入用的」，
     * 会去找无参构造器并报 {@code No default constructor found} 让服务起不来。
     *
     * <p>这个缺陷暴露得晚，因为单构造器时 Spring 4.3+ 会自动注入、不需要注解；
     * 一旦加了「供测试注入」的第二个构造器就立刻炸。同类的还有 t33 的 notification-service。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public SceneTerminologyService(AnalyticsProperties props, ObjectMapper mapper) {
        this.fetcher = new SceneConfigFetcher(props.getGraphBaseUrl(), "metrics,terminology", mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                Duration.ofMillis(props.getUpstreamTimeoutMs()), props.getScreenCacheSeconds() * 1000L);
    }

    /** 供测试注入。 */
    SceneTerminologyService(SceneConfigFetcher fetcher) {
        this.fetcher = fetcher;
    }

    /**
     * 术语查表。
     *
     * @param key 术语键（如 {@code student}）
     * @return 中文名；配置不可用或没有该键时返回原 key
     */
    public Term term(String key) {
        SceneSnapshot snapshot = snapshotForRequest();
        String value = snapshot.terminology().get(key);
        if (value != null && !value.isBlank()) {
            return new Term(key, value, SOURCE_SCENE, snapshot.degraded(), snapshot.stale(),
                    reasonOf(snapshot));
        }
        if (!snapshot.degraded()) {
            // 配置是好的但没这个键：记下来，否则「术语表漏了」和「术语就是这样」看起来一样
            log.debug("术语表缺少 key={}，回退原 key", key);
        }
        return new Term(key, key, SOURCE_KEY, snapshot.degraded(), snapshot.stale(), reasonOf(snapshot));
    }

    /**
     * 指标展示名。
     *
     * <p>指标键与场景配置的 {@code metrics[].key} 不同名（那边是 {@code studyScore}，
     * 这边是接口路径里的 {@code student-growth}）。查不到时回退原键，
     * 不做「把 kebab 转成中文」这种猜测——猜出来的名字比原键更容易误导。
     */
    public Term metricLabel(String metricKey) {
        SceneSnapshot snapshot = snapshotForRequest();
        SceneSnapshot.Metric m = snapshot.metrics().get(metricKey);
        if (m != null && m.label() != null && !m.label().isBlank()) {
            return new Term(metricKey, m.label(), SOURCE_SCENE, snapshot.degraded(), snapshot.stale(),
                    reasonOf(snapshot));
        }
        return new Term(metricKey, metricKey, SOURCE_KEY, snapshot.degraded(), snapshot.stale(),
                reasonOf(snapshot));
    }

    public SceneSnapshot snapshot() {
        return snapshotForRequest();
    }

    /**
     * 按「请求者所属场景」取快照。
     *
     * <p>{@code fetcher.current()} 只认全局激活场景；员工/医护账号明明带着
     * {@code X-User-Scene}，术语却仍取全局那一份，于是同一块面板出现
     * 「数字是企业口径、标题是校园术语」的混搭。
     *
     * <p>无 web 上下文（定时任务、单测）时自然回落到全局，行为与改造前一致。
     */
    private SceneSnapshot snapshotForRequest() {
        String scene = boundSceneId();
        return scene == null ? fetcher.current() : fetcher.currentForScene(scene);
    }

    /** 网关注入的账号场景；没有（管理员/离线任务）时返回 null。 */
    private String boundSceneId() {
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes s) {
                String v = s.getRequest().getHeader("X-User-Scene");
                return v == null || v.isBlank() ? null : v;
            }
        } catch (Throwable ignored) {
            // 无 web 上下文时按全局场景走
        }
        return null;
    }

    public long failureCount() {
        return fetcher.failureCount();
    }

    private static String reasonOf(SceneSnapshot snapshot) {
        if (!snapshot.stale()) {
            return snapshot.degradeReason();
        }
        String raw = snapshot.degradeReason();
        return "沿用上次成功配置（刷新失败：" + (raw == null ? "未知原因" : raw) + "）";
    }

    /**
     * @param key       查询用的键
     * @param label     展示名；配置不可用或没有该键时等于 key
     * @param source    {@link #SOURCE_SCENE} 或 {@link #SOURCE_KEY}
     * @param degraded  场景配置是否不可用
     * @param stale     不可用的形态：true 表示用的是旧值
     * @param degradeReason 不可用原因
     */
    public record Term(String key, String label, String source, boolean degraded, boolean stale,
                       String degradeReason) {
    }
}
