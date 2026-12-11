package com.campus.notify.service;

import com.campus.common.scene.SceneConfigFetcher;
import com.campus.common.scene.SceneSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 模板标题术语的场景口径（第十六轮 t33）。
 *
 * <h3>为什么模板标题该走场景配置</h3>
 * 模板是静态文本，与术语表语义一致：「预警」「接单员」这类词在九个服务里叫同一个名字，
 * 改文案不用逐个服务发版。这是 t15 判定的「风险最低」的那一类——不涉及判定逻辑、
 * 不涉及安全边界，纯展示。
 *
 * <h3>为什么复用 campus-common 的刷新链路</h3>
 * t15 已把「拉取 → 解析 → 缓存 → 失败降级 → 并发单飞」下沉到 {@link SceneConfigFetcher}。
 * 本服务另写一套的结果是第二份降级口径，而口径不一致正是 t15 要消除的问题本身。
 *
 * <h3>降级：保留上次成功配置，只有从未成功过才回落基线</h3>
 * 与 t15 同口径。{@code degraded}（不是当前配置）与 {@code stale}（曾是配置但刷新失败）
 * 分开标记——合并成一个布尔值，排障时分不清「配错了」还是「图服务挂了」。
 *
 * <h3>模板 code 与术语 key 不同名，需要别名表</h3>
 * 模板 code 是 {@code WARNING_NOTIFY} / {@code WELCOME} / {@code SYSTEM_NOTICE}，
 * 而术语表的 key 是业务实体（{@code warning} / {@code student}）。
 * 两侧命名口径本来就不一样，直接按 code 查永远查不到、永远回退 yml 兜底——
 * <b>那正是 t15 发现的「接入了等于没接」</b>。
 *
 * <p>别名表写在消费侧（本类），不改任一侧的 key：模板 code 已经进了
 * {@code notice_template} 表与 Nacos 配置，术语 key 被其它服务共用，改任一侧都要动存量。
 */
@Component
public class SceneTemplateTerminology {

    private static final Logger log = LoggerFactory.getLogger(SceneTemplateTerminology.class);

    /** 展示名来源标识，进接口出参与日志，让调用方知道这个名字是哪来的。 */
    public static final String SOURCE_SCENE = "scene";
    public static final String SOURCE_FALLBACK = "fallback";

    /**
     * 模板 code → 术语 key。
     *
     * <p>只映射「标题里的核心名词」：模板标题是「困难学生预警」，其中可被场景化的词是
     * 「预警」（{@code warning}）与「学生」（{@code student}）。
     * 整句替换不做——那等于把模板搬进术语表，而术语表刻意只有单层 key→中文名。
     */
    private static final Map<String, String[]> TEMPLATE_TERMS = Map.of(
            "WARNING_NOTIFY", new String[]{"warning", "student"},
            "WELCOME", new String[]{"student"},
            "SYSTEM_NOTICE", new String[]{}
    );

    private final SceneConfigFetcher fetcher;

    /**
     * 容器装配入口。
     *
     * <p>必须显式标 {@code @Autowired}：本类有两个构造器，Spring 不猜"哪个是注入用的"，
     * 会去找无参构造器并报 {@code NoSuchMethodException} 让服务起不来
     * （实测踩到：真实冒烟时通知服务启动失败）。选三参这个，因为单参那个的语义是
     * "注入自定义 fetcher"，只该由测试调用。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public SceneTemplateTerminology(
            @Value("${notify.scene.graph-base-url:}") String graphBaseUrl,
            @Value("${notify.scene.cache-seconds:30}") long cacheSeconds,
            ObjectMapper mapper) {
        this.fetcher = new SceneConfigFetcher(graphBaseUrl, "terminology", mapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                Duration.ofMillis(1200), Math.max(0L, cacheSeconds) * 1000L);
    }

    /** 供测试注入。 */
    SceneTemplateTerminology(SceneConfigFetcher fetcher) {
        this.fetcher = fetcher;
    }

    /**
     * 取某个模板可用的术语。
     *
     * @param templateCode 模板 code
     * @return 术语键值；配置不可用或该模板无场景化术语时为空 Map（调用方用 yml/内置兜底）
     */
    public Terms termsOf(String templateCode) {
        String[] keys = TEMPLATE_TERMS.get(templateCode);
        if (keys == null || keys.length == 0) {
            // 未登记别名或该模板没有场景化术语：如实返回空，调用方用兜底
            return new Terms(Map.of(), SOURCE_FALLBACK, false, false, null);
        }
        SceneSnapshot snapshot = fetcher.current();
        Map<String, String> resolved = new LinkedHashMap<>();
        for (String key : keys) {
            String value = snapshot.terminology().get(key);
            if (value != null && !value.isBlank()) {
                resolved.put(key, value);
            }
        }
        if (resolved.isEmpty()) {
            // 配置是好的但一个词都没命中：与「配置不可用」不同，这里不标 degraded
            if (!snapshot.degraded()) {
                log.debug("模板 {} 的术语在场景配置里一个都没命中，回退兜底", templateCode);
            }
            return new Terms(Map.of(), SOURCE_FALLBACK, snapshot.degraded(), snapshot.stale(),
                    reasonOf(snapshot));
        }
        return new Terms(resolved, SOURCE_SCENE, snapshot.degraded(), snapshot.stale(),
                reasonOf(snapshot));
    }

    /**
     * 用术语渲染标题。
     *
     * <p>只替换标题里出现的术语词，不做整句重写：模板标题是人工维护的文案，
     * 整句替换等于把文案的所有权从运营手里拿走。
     *
     * @param templateCode 模板 code
     * @param fallbackTitle yml/内置兜底标题
     * @return 渲染后的标题；术语不可用时原样返回兜底
     */
    public String renderTitle(String templateCode, String fallbackTitle) {
        Terms terms = termsOf(templateCode);
        if (terms.values().isEmpty() || fallbackTitle == null || fallbackTitle.isBlank()) {
            return fallbackTitle;
        }
        String out = fallbackTitle;
        for (Map.Entry<String, String> e : terms.values().entrySet()) {
            // 只替换与术语 key 同名的中文词？不行——key 是英文。
            // 这里做的是「把兜底标题里与术语含义重复的中文词，替换成场景配置的叫法」，
            // 但兜底标题里写的是中文，术语 key 是英文，两者无法直接匹配。
            // 因此实际做法是：术语值非空时，用它替换兜底标题里对应的旧词。
            // 旧词来自术语 key 的中文默认名，见 DEFAULT_ZH。
            String old = DEFAULT_ZH.get(e.getKey());
            if (old != null && out.contains(old)) {
                out = out.replace(old, e.getValue());
            }
        }
        return out;
    }

    /**
     * 术语 key 的出厂中文名。
     *
     * <p>这是「替换的锚点」：兜底标题里写的是「预警」，而术语 key 是 {@code warning}，
     * 只有知道 key 的出厂中文名才能找到该替换哪个词。出厂名与场景配置不一致时，
     * 以场景配置为准——这正是本功能的意义。
     */
    private static final Map<String, String> DEFAULT_ZH = Map.of(
            "warning", "预警",
            "student", "学生",
            "teacher", "教师",
            "counselor", "辅导员",
            "course", "课程",
            "dept", "院系",
            "class", "班级"
    );

    public SceneSnapshot snapshot() {
        return fetcher.current();
    }

    public long refreshCount() {
        return fetcher.refreshCount();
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
     * @param values     命中的术语（key → 场景配置的中文名）
     * @param source     {@link #SOURCE_SCENE} 或 {@link #SOURCE_FALLBACK}
     * @param degraded   场景配置是否不可用
     * @param stale      不可用的形态：true 表示用的是上次成功的旧值
     * @param degradeReason 不可用原因
     */
    public record Terms(Map<String, String> values, String source, boolean degraded, boolean stale,
                        String degradeReason) {
        public Terms {
            values = values == null ? Map.of() : Map.copyOf(values);
        }
    }
}
