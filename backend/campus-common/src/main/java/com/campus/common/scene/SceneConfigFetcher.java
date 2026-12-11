package com.campus.common.scene;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 场景配置刷新链路（第九轮候选10 的共用实现）。
 *
 * <h3>为什么放在 campus-common 而不是每个服务各写一份</h3>
 * 九个服务需要的是同一条链路：拉取 → 解析 → 缓存 → 失败降级 → 并发保护。
 * 各写一份的结果是九个「差不多但不一样」的降级口径，而配置口径不一致正是这个候选要解决的问题本身。
 *
 * <h3>刷新失败为什么保留旧配置而不是回落基线</h3>
 * 基线只有三个术语，回落它等于把「图服务暂时连不上」放大成「所有术语都没了」。
 * 旧配置至少是上一个正确的场景口径。代价是必须让调用方知道这份内容可能过期，
 * 所以 {@link SceneSnapshot#stale()} 与 {@code degradeReason} 会如实带上。
 *
 * <h3>为什么是单飞（single-flight）而不是每次都拉</h3>
 * 缓存过期的那一刻，如果十个请求同时进来，十个都会去拉图服务——这叫缓存击穿。
 * 这里用一把锁加双重检查：只有第一个线程真去拉，其余线程等它拉完后直接读结果。
 * 用 {@link ReentrantLock} 而不是 synchronized，是为了让「等锁」有超时，
 * 上游卡住时不能把请求线程一直挂着。
 */
public class SceneConfigFetcher {

    private static final Logger log = LoggerFactory.getLogger(SceneConfigFetcher.class);

    /** 场景模型接口路径（契约 §4.16 / 第九轮候选10）。 */
    public static final String PATH_MODEL = "/api/graph/scene/model";

    private final String baseUrl;
    private final String fields;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final Duration timeout;
    private final long cacheMillis;
    private final ReentrantLock refreshLock = new ReentrantLock();

    /** 最近一次成功拿到的真实配置；从未成功过时为 null。 */
    private volatile SceneSnapshot lastGood;
    /** 当前对外暴露的快照（可能是基线、旧配置或新配置）。 */
    private volatile SceneSnapshot current;
    private volatile long cacheExpireAt;
    private final AtomicLong refreshCount = new AtomicLong();
    private final AtomicLong failureCount = new AtomicLong();

    public SceneConfigFetcher(String baseUrl, String fields, ObjectMapper mapper,
                              HttpClient http, Duration timeout, long cacheMillis) {
        this.baseUrl = baseUrl;
        this.fields = fields == null || fields.isBlank() ? "metrics,rules,terminology" : fields;
        this.mapper = mapper;
        this.http = http;
        this.timeout = timeout;
        this.cacheMillis = Math.max(0L, cacheMillis);
    }

    /** 取当前快照；缓存有效则直接返回，过期则刷新（并发时只有一个线程真去拉）。 */
    public SceneSnapshot current() {
        SceneSnapshot c = current;
        long now = System.currentTimeMillis();
        if (c != null && cacheExpireAt > now) {
            return c;
        }
        return doRefresh(false);
    }

    /**
     * 强制刷新一次，忽略缓存有效期。
     *
     * <p>管理端改完配置后要立即生效时用；正常读取走 {@link #current()}。
     * 与 {@link #current()} 的区别只有一处：不做「等锁期间别人已刷完就复用」的双重检查。
     * 少了这一处，强制刷新在并发下会被别人的结果顶掉，调用方以为取到了新配置，
     * 实际拿的还是缓存里的旧值——这种「说刷新了但没刷」比不提供刷新更误导。
     *
     * <p>并发时仍只有一个线程真去拉：锁保证串行，其余线程等它完成后返回同一个结果。
     */
    public SceneSnapshot refreshAndGet() {
        return doRefresh(true);
    }

    /**
     * 按「调用方所属场景」取快照。
     *
     * <p>为什么要这个入口：{@link #current()} 只认全局激活场景，术语因此永远是
     * 同一个域的词。员工账号读到「院系分布」「第 1 组」，而同一屏的数字是按
     * 企业口径算的——同一块面板两套语言。
     *
     * <p>调用方（analytics 等）从网关注入的 {@code X-User-Scene} 拿到账号场景传进来；
     * 传入值与缓存快照的场景不一致时视为缓存未命中，重新拉取。
     * 这与缓存击穿无关：不同场景本来就要不同内容，共用一个槽位才是错的。
     *
     * @param sceneId 账号绑定场景；null/空表示没有声明，等价于 {@link #current()}
     */
    public SceneSnapshot currentForScene(String sceneId) {
        if (sceneId == null || sceneId.isBlank()) {
            return current();
        }
        SceneSnapshot c = current;
        long now = System.currentTimeMillis();
        if (c != null && cacheExpireAt > now && sceneId.equals(c.sceneId())) {
            return c;
        }
        return doRefresh(false, sceneId);
    }

    private SceneSnapshot doRefresh(boolean force) {
        return doRefresh(force, null);
    }

    private SceneSnapshot doRefresh(boolean force, String sceneId) {
        boolean locked = false;
        try {
            locked = refreshLock.tryLock(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fallbackOnFailure("刷新等待被中断");
        }
        if (!locked) {
            // 等不到锁说明另一个线程正在拉且已经卡住：直接用当前值，不再叠加一次超时等待
            log.debug("场景配置刷新等锁超时，沿用当前快照");
            SceneSnapshot c = current;
            return c != null ? c : fallbackOnFailure("刷新等待超时且无历史配置");
        }
        try {
            long now = System.currentTimeMillis();
            // 双重检查：等锁期间别的线程可能已经刷完了。强制刷新跳过这一步，
            // 否则「刷新」在并发下会被别人的结果顶掉，变成一次空操作
            SceneSnapshot c = current;
            /* 缓存命中还要求「场景一致」。
             *
             * 这个缓存只有一格：第一个请求（比如企业）拉完写入后，
             * 随后的校园请求进来时 cacheExpireAt 仍有效，于是直接拿到企业快照——
             * 三个场景的术语互相覆盖，表现为大屏无论什么账号都显示「部门1」。
             * 场景不同视为未命中，重新拉取。 */
            boolean sameScene = sceneId == null || sceneId.isBlank()
                    || (c != null && sceneId.equals(c.sceneId()));
            if (!force && c != null && cacheExpireAt > now && sameScene) {
                return c;
            }
            SceneSnapshot fresh = fetch(sceneId);
            current = fresh;
            cacheExpireAt = now + cacheMillis;
            return fresh;
        } finally {
            refreshLock.unlock();
        }
    }

    /** 清缓存并丢弃历史快照，供测试与「切场景后立即重取」使用。 */
    public void invalidate() {
        refreshLock.lock();
        try {
            lastGood = null;
            current = null;
            cacheExpireAt = 0L;
        } finally {
            refreshLock.unlock();
        }
    }

    public long refreshCount() {
        return refreshCount.get();
    }

    public long failureCount() {
        return failureCount.get();
    }

    // ------------------------------------------------------------------ 私有

    private SceneSnapshot fetch(String sceneId) {
        refreshCount.incrementAndGet();
        String base = baseUrl;
        if (base == null || base.isBlank()) {
            // 没配上游地址不是错误，是「这一档不接图服务」。仍要给原因，否则降级无从解释。
            return fallbackOnFailure("未配置场景服务地址（graph-base-url）");
        }
        String url = trimTrailingSlash(base) + PATH_MODEL + "?fields=" + fields;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(timeout)
                    .header("Accept", "application/json");
            /* 把账号场景转给图服务：/scene/model 支持按 X-User-Scene 返回对应域。
             * 不带这个头，这里拉到的永远是全局激活场景的术语。 */
            if (sceneId != null && !sceneId.isBlank()) {
                builder.header("X-User-Scene", sceneId);
            }
            HttpRequest req = builder.GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return fallbackOnFailure("场景模型接口返回 HTTP " + resp.statusCode());
            }
            return parse(resp.body());
        } catch (java.net.http.HttpTimeoutException e) {
            log.debug("场景模型拉取超时: {}", e.getMessage());
            return fallbackOnFailure("场景模型拉取超时（" + timeout.toMillis() + "ms）");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fallbackOnFailure("场景模型拉取被中断");
        } catch (Exception e) {
            // 连接被拒、DNS、JSON 结构不对都走这里：降级而不是让整个服务不可用
            log.debug("场景模型拉取失败: {}", e.getMessage());
            return fallbackOnFailure("场景模型拉取失败：" + e.getMessage());
        }
    }

    /**
     * 失败时的回落：有历史配置就用它并标 stale，没有才用基线。
     *
     * <p>两条分支都要打 warn 日志：降级必须被看见，否则「用的不是当前配置」这件事
     * 只会体现为业务上莫名其妙的旧文案。
     */
    private SceneSnapshot fallbackOnFailure(String reason) {
        failureCount.incrementAndGet();
        SceneSnapshot good = lastGood;
        if (good != null) {
            SceneSnapshot stale = good.asStale(reason);
            current = stale;
            log.warn("场景配置刷新失败，沿用上次成功配置（version={}）：{}", good.version(), reason);
            return stale;
        }
        SceneSnapshot base = SceneSnapshot.baseline(reason);
        current = base;
        log.warn("场景配置刷新失败且无历史配置，使用基线：{}", reason);
        return base;
    }

    /**
     * 解析 {@code {code, msg, data:{...}}}。
     *
     * <p>三条判定都不省：{@code code != 0} 是业务失败；{@code data.degraded == true} 是
     * 图服务自己已降级——此时它给的是硬编码基线，本服务必须跟着标降级，
     * 否则两层降级叠起来，最终看见的仍是一份「看起来正常」的配置。
     */
    SceneSnapshot parse(String body) throws java.io.IOException {
        JsonNode root = mapper.readTree(body);
        int code = root.path("code").asInt(-1);
        if (code != 0) {
            return fallbackOnFailure("场景模型接口返回业务错误 code=" + code
                    + " msg=" + root.path("msg").asText(""));
        }
        JsonNode data = root.path("data");
        if (!data.isObject()) {
            return fallbackOnFailure("场景模型接口返回体缺少 data");
        }
        boolean upstreamDegraded = data.path("degraded").asBoolean(false);
        String upstreamReason = data.path("degradeReason").asText("");

        Map<String, SceneSnapshot.Metric> metrics = new LinkedHashMap<>();
        for (JsonNode m : data.path("metrics")) {
            String key = m.path("key").asText("");
            if (key.isBlank()) {
                continue;
            }
            metrics.put(key, new SceneSnapshot.Metric(key, m.path("label").asText(key),
                    m.path("kind").asText(""), m.path("weight").asDouble(0d), readInputs(m)));
        }
        Map<String, SceneSnapshot.Rule> rules = new LinkedHashMap<>();
        for (JsonNode r : data.path("rules")) {
            String key = r.path("key").asText("");
            if (key.isBlank()) {
                continue;
            }
            rules.put(key, new SceneSnapshot.Rule(key, r.path("label").asText(key),
                    r.path("severity").asText("")));
        }
        Map<String, String> terminology = new LinkedHashMap<>();
        JsonNode term = data.path("terminology");
        if (term.isObject()) {
            term.fields().forEachRemaining(e -> terminology.put(e.getKey(), e.getValue().asText("")));
        }

        SceneSnapshot snapshot = new SceneSnapshot(
                data.path("sceneId").asText("campus"),
                data.path("name").asText("campus"),
                data.path("version").asText(""),
                data.path("tenantId").asText(null),
                upstreamDegraded,
                false,
                upstreamDegraded ? "上游场景服务已降级：" + upstreamReason : null,
                metrics, rules, terminology, System.currentTimeMillis());

        if (!upstreamDegraded) {
            // 只把「真正来自配置」的快照记为历史：把上游的降级内容记成 lastGood，
            // 会让下一次失败时「沿用旧配置」沿用到一份本身就是基线的数据
            lastGood = snapshot;
        }
        return snapshot;
    }

    private static java.util.List<String> readInputs(JsonNode metric) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (JsonNode i : metric.path("inputs")) {
            out.add(i.asText());
        }
        return out;
    }

    private static String trimTrailingSlash(String url) {
        String s = url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
