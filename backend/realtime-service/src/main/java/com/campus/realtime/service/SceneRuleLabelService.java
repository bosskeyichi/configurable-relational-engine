package com.campus.realtime.service;

import com.campus.common.scene.SceneConfigFetcher;
import com.campus.common.scene.SceneSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.campus.realtime.core.rule.RuleConfig;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

/**
 * 预警规则名的场景口径来源（第九轮候选10 的服务2）。
 *
 * <h3>只取规则名，不取判定参数</h3>
 * 判定参数（days / amount / timezone）来自本服务自己的 {@code warning_rule} 表，
 * 由管理端 {@code PUT /api/admin/realtime/rules} 修改、{@link RuleCache} 每 60s 刷新。
 * 这里<b>只</b>取展示用的 {@code label} 与 {@code severity}。
 *
 * <p>原因：判定口径写在哪，决定了「改一个数字要动几个地方」。把阈值也搬到场景配置，
 * 就等于同一份阈值有了两个来源——数据库里一份、场景文件里一份，而 Flink 作业读的是前者。
 * 那时改场景文件不生效、改数据库又和场景配置对不上，比现在更糟。
 * 规则名是纯文案，搬到场景配置没有这个风险，且正好解决「同一个规则在九个服务里叫九个名字」。
 *
 * <h3>降级</h3>
 * 配置取不到时返回调用方给的兜底名（数据库里的 rule_name），并标 {@code source=db}。
 * 刷新失败会沿用上次成功的场景口径并标 stale —— 与 ai-service 共用同一条刷新链路。
 */
@Service
public class SceneRuleLabelService {

    private static final Logger log = LoggerFactory.getLogger(SceneRuleLabelService.class);

    /** 规则名展示结果的来源标识，进接口出参，让调用方知道这个名字是哪来的。 */
    public static final String SOURCE_SCENE = "scene";
    public static final String SOURCE_DB = "db";

    private final SceneConfigFetcher fetcher;

    /**
     * 容器按这段类所在的 Spring 版本走默认构造实例化时，只有带参构造器会直接
     * 抛 NoSuchMethodException 并让整个服务启动失败。无参构造用同一套默认参数
     * 建出 fetcher，保证「没配 graph-base-url」时仍能降级到数据库规则名。
     */
    public SceneRuleLabelService() {
        this("", 30L, new ObjectMapper());
    }

    public SceneRuleLabelService(
            @Value("${campus.realtime.graph-base-url:}") String graphBaseUrl,
            @Value("${campus.realtime.scene-cache-seconds:30}") long cacheSeconds,
            ObjectMapper mapper) {
        this.fetcher = new SceneConfigFetcher(graphBaseUrl, "rules", mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                Duration.ofMillis(1200), Math.max(0L, cacheSeconds) * 1000L);
    }

    /** 供测试注入短超时/自定义传输。 */
    SceneRuleLabelService(SceneConfigFetcher fetcher) {
        this.fetcher = fetcher;
    }

    /**
     * 一条规则的展示名。
     *
     * @param ruleCode 规则编码（如 {@code LOW_CONSUME_3D}）
     * @param fallback 配置不可用时的兜底名（数据库 {@code warning_rule.rule_name}）
     */
    /**
     * 库里的规则码 → 场景配置里的规则 key。
     *
     * <p>两侧命名口径本来就不一致：场景配置是业务概念（{@code LOW_CONSUME}），
     * 数据库是判定口径（{@code LOW_CONSUME_3D}，带「3 天」）。端到端冒烟时发现的：
     * 不做映射的话，规则名永远查不到、永远回退数据库名，接入了等于没接。
     *
     * <p>映射写在这里而不是去改任一侧的 key：场景配置的 key 是跨场景复用的业务概念，
     * 数据库的 rule_code 已经进唯一键 {@code uk_tenant_subject_bucket_rule}，
     * 改任何一侧都要动存量数据。别名表是唯一不需要迁移的做法。
     */
    private static final Map<String, String> SCENE_KEY_ALIAS = Map.of(
            RuleConfig.DEFAULT_RULE_CODE, "LOW_CONSUME");

    public RuleLabel label(String ruleCode, String fallback) {
        SceneSnapshot snapshot = fetcher.current();
        SceneSnapshot.Rule rule = snapshot.rules().get(sceneKeyOf(ruleCode));
        if (rule != null && rule.label() != null && !rule.label().isBlank()) {
            return new RuleLabel(rule.label(), rule.severity(), SOURCE_SCENE, snapshot.degraded(),
                    snapshot.stale(), reasonOf(snapshot));
        }
        // 场景配置里没有这条规则：用数据库的名字，但把「没在配置里」这件事记下来。
        // 静默回退会让「配置漏了这条规则」看起来和「配置就是这个名字」完全一样。
        if (!snapshot.degraded()) {
            log.debug("场景配置缺少规则 {}，回退数据库名 {}", ruleCode, fallback);
        }
        return new RuleLabel(fallback, null, SOURCE_DB, snapshot.degraded(),
                snapshot.stale(), reasonOf(snapshot));
    }

    /** 库里规则码对应的场景 key；没有别名时按同名查找。 */
    static String sceneKeyOf(String ruleCode) {
        return SCENE_KEY_ALIAS.getOrDefault(ruleCode, ruleCode);
    }

    /**
     * 降级原因。
     *
     * <p>stale 时把原因改写成「沿用上次成功配置（刷新失败：…）」：调用方看到的
     * 「HTTP 500」本身没错，但光有它读不出「现在用的是旧值还是基线」。
     * 与 ai-service 的措辞保持一致，两个服务的日志能对得上。
     */
    private static String reasonOf(SceneSnapshot snapshot) {
        if (!snapshot.stale()) {
            return snapshot.degradeReason();
        }
        String raw = snapshot.degradeReason();
        return "沿用上次成功配置（刷新失败：" + (raw == null ? "未知原因" : raw) + "）";
    }

    /** 当前场景快照，供冒烟与监控判断配置是否接上。 */
    public SceneSnapshot snapshot() {
        return fetcher.current();
    }

    public long refreshCount() {
        return fetcher.refreshCount();
    }

    public long failureCount() {
        return fetcher.failureCount();
    }

    /**
     * @param name        展示名
     * @param severity    场景配置里的严重度；配置没有这条规则时为 null
     * @param source      {@link #SOURCE_SCENE} 或 {@link #SOURCE_DB}
     * @param degraded    场景配置是否不可用（含「从未取到」与「刷新失败沿用旧值」两种情况）
     * @param stale       不可用的具体形态：true 表示用的是上一次成功的旧值，false 表示没有可用值
     * @param degradeReason 不可用原因，可用时为 null
     */
    public record RuleLabel(String name, String severity, String source, boolean degraded,
                            boolean stale, String degradeReason) {
    }
}
