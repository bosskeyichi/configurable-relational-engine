package com.campus.user.service;

import com.campus.common.scene.SceneConfigFetcher;
import com.campus.common.scene.SceneSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 画像标签的展示名（第十六轮 t34：标签口径改造）。
 *
 * <h3>为什么展示名不该存在表里</h3>
 * {@code portrait_tag.tag_name} 是<b>数据</b>，不是配置。数据层应该只存稳定标识符
 * （{@code tag_code}），展示名由配置驱动——这样改文案不用重跑批处理，
 * 也不会出现「同一份数据在两处叫不同名字」。
 *
 * <p>本次把 {@code tag_name} 降级为历史列：读侧不再用它，展示名一律走本类。
 * 表结构变更（是否删列）需项目负责人确认后才执行，见 docs/第十六轮标签口径改造.md。
 *
 * <h3>为什么配置缺失时回落 tag_code 而不是历史 tag_name</h3>
 * 回落 {@code tag_name} 等于让同一个字段有两个来源：新数据走配置、旧数据走表，
 * 而两者的口径会随时间漂移。回落 {@code tag_code} 只有一个口径——
 * 界面上显示 {@code BOOKWORM} 很难看，但它是稳定的、不会骗人的。
 * 「难看但一致」优于「好看但可能对不上」。
 *
 * <h3>为什么复用 campus-common 的刷新链路</h3>
 * 与 t15 / t33 同一条链路（拉取/缓存/失败降级/单飞），不另写一套。
 */
@Component
public class PortraitTagLabelService {

    private static final Logger log = LoggerFactory.getLogger(PortraitTagLabelService.class);

    /** 展示名来源标识，进接口出参，让调用方知道这个名字是哪来的。 */
    public static final String SOURCE_SCENE = "scene";
    public static final String SOURCE_CODE = "code";

    private final SceneConfigFetcher fetcher;

    @Autowired
    public PortraitTagLabelService(
            @Value("${campus.user.scene.graph-base-url:}") String graphBaseUrl,
            @Value("${campus.user.scene.cache-seconds:30}") long cacheSeconds,
            ObjectMapper mapper) {
        this.fetcher = new SceneConfigFetcher(graphBaseUrl, "terminology", mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                Duration.ofMillis(1200), Math.max(0L, cacheSeconds) * 1000L);
    }

    /** 供测试注入。 */
    PortraitTagLabelService(SceneConfigFetcher fetcher) {
        this.fetcher = fetcher;
    }

    /**
     * 批量解析展示名。
     *
     * <p>批量而不是逐个：一次标签列表请求要解析 N 个 code，逐个查会把同一份快照读 N 次
     * （虽然有缓存，但每次都要走一次 volatile 读与 Map 查找）。
     *
     * @param tagCodes 标签编码，可为空
     * @return 解析结果，含 code → 展示名与来源标识
     */
    public Labels labelsOf(java.util.List<String> tagCodes) {
        if (tagCodes == null || tagCodes.isEmpty()) {
            return new Labels(Map.of(), SOURCE_CODE, false, false, null);
        }
        SceneSnapshot snapshot = fetcher.current();
        Map<String, String> resolved = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();
        for (String code : tagCodes) {
            if (code == null || code.isBlank()) {
                continue;
            }
            String label = snapshot.terminology().get(code);
            if (label != null && !label.isBlank()) {
                resolved.put(code, label);
                sources.put(code, SOURCE_SCENE);
            } else {
                // 配置是好的但没这个 code：回落 code 本身，不回落历史 tag_name
                resolved.put(code, code);
                sources.put(code, SOURCE_CODE);
                if (!snapshot.degraded()) {
                    log.debug("术语表缺少标签 code={}，回退原 code", code);
                }
            }
        }
        return new Labels(resolved, SOURCE_SCENE, snapshot.degraded(), snapshot.stale(),
                reasonOf(snapshot), sources);
    }

    /** 单个标签的展示名；缺失时返回 code 本身。 */
    public String labelOf(String tagCode) {
        return labelsOf(java.util.List.of(tagCode)).values()
                .getOrDefault(tagCode, tagCode);
    }

    public SceneSnapshot snapshot() {
        return fetcher.current();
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
     * 批量解析结果。
     *
     * @param values      code → 展示名（总是有值：命中配置给配置值，否则给 code 本身）
     * @param source      整体来源标识：有任一 code 命中配置即 {@code scene}
     * @param degraded    场景配置是否不可用
     * @param stale       不可用的形态：true 表示用的是上次成功的旧值
     * @param degradeReason 不可用原因
     * @param perCodeSources 每个 code 各自的来源（scene / code）
     */
    public record Labels(Map<String, String> values, String source, boolean degraded, boolean stale,
                         String degradeReason, Map<String, String> perCodeSources) {

        public Labels(Map<String, String> values, String source, boolean degraded, boolean stale,
                      String degradeReason) {
            this(values, source, degraded, stale, degradeReason, Map.of());
        }

        public Labels {
            values = values == null ? Map.of() : Map.copyOf(values);
            perCodeSources = perCodeSources == null ? Map.of() : Map.copyOf(perCodeSources);
        }
    }
}
