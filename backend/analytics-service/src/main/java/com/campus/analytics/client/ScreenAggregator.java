package com.campus.analytics.client;

import com.campus.analytics.config.AnalyticsProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 上游并行聚合（契约 §9.1 要求并行，P95 ≤2s）。
 *
 * <p>并行而不是串行：四路上游各自 1.2s 超时，串行最坏 4.8s 必然击穿大屏 SLA；
 * 并行后整体耗时约等于最慢的一路。
 *
 * <p>线程池固定 4 个守护线程：每次大屏请求最多占用 4 个线程，
 * 池子不随并发增长，避免高并发下把线程数打爆。
 *
 * <p>图规模（/api/graph/overview）单独占一路：大屏 graphSummary 的节点/边数必须来自图库真实计数，
 * 之前用常量兜底的做法等于把假数字当真实数据展示，比明说"取不到"危害更大。
 */
@Component
public class ScreenAggregator {

    private final UpstreamClient client;
    private final AnalyticsProperties props;
    private final ExecutorService pool;

    public ScreenAggregator(UpstreamClient client, AnalyticsProperties props) {
        this.client = client;
        this.props = props;
        this.pool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "analytics-upstream");
            t.setDaemon(true);
            return t;
        });
    }

    /** 四路并行拉取结果；任一为 null 表示该路不可用，由调用方如实置空而不是编造。 */
    /** 无场景版本：供单测与离线调用，等价于「不声明场景」，下游回落默认。 */
    public UpstreamBundle fetchAll() {
        return fetchAll(null);
    }

    public UpstreamBundle fetchAll(String sceneId) {
        /* 场景由调用方在主线程取好再传进来，不在这里读 RequestContextHolder。
         *
         * 下面的取数都在线程池里跑，而 RequestContextHolder 默认不跨线程传递：
         * 在异步线程里读请求头拿到的是 null，下游于是按默认场景（campus）取数。
         * 分库后这等于「医院大屏去查校园库」——Patient 计数在那个库不存在，
         * 表现是 KPI 恒为「—」、分布项 0 项，而不是报错。
         *
         * 这曾经是隐性 bug：单库时 campus 的 byType 里恰好有需要的一切，
         * 只有分场景/分库后才暴露。 */
        CompletableFuture<JsonNode> userFuture = CompletableFuture.supplyAsync(
                () -> client.getData(props.getUserBaseUrl(), "/api/users/students?page=1&size=1", sceneId), pool);
        /* 排行按场景选数据源：
         *   campus     → PageRank 课程榜（结构中心性）
         *   enterprise → PageRank 项目榜
         *   hospital   → 医生按 caseCount 排（诊疗量，不是中心性）
         *
         * 医院不能复用 PageRank：那里的主实体是就诊（visit），
         * 榜单会给出一串「就诊1/就诊2」，而页面标题是「医生诊疗排行」——
         * 看的人找不到一个医生名字。 */
        CompletableFuture<JsonNode> rankFuture = CompletableFuture.supplyAsync(
                () -> {
                    if ("hospital".equalsIgnoreCase(sceneId)) {
                        return client.getData(props.getGraphBaseUrl(),
                                "/api/graph/rank/entity?label=Doctor&metric=caseCount&top=10", sceneId);
                    }
                    return client.getData(props.getGraphBaseUrl(), "/api/graph/rank/courses?top=10", sceneId);
                }, pool);
        CompletableFuture<JsonNode> overviewFuture = CompletableFuture.supplyAsync(
                () -> client.getData(props.getGraphBaseUrl(), "/api/graph/overview", sceneId), pool);
        CompletableFuture<JsonNode> realtimeFuture = CompletableFuture.supplyAsync(
                () -> client.getData(props.getRealtimeBaseUrl(), "/api/realtime/metrics", sceneId), pool);
        /* 节点目录：按图标签的实体计数（{@code byType}）。
         *
         * <p>为什么大屏需要它：user-service 只有学生分页，没有员工/医护的清单接口。
         * 企业、医院场景的「成员总数」如果继续读 {@code /api/users/students}，
         * 拿到的是另一个业务域的数字——数字是真的，口径是错的，这比留空更难发现。
         * 图服务的 node-catalog/stats 按 {@code graphLabel} 统计，是唯一跨场景都成立的真实计数源。
         *
         * <p>与 graphOverview 分开占一路：overview 给的是全图节点/边总数（展示口径），
         * stats 给的是按类型的分布（对账口径），两个接口的可用性互不影响。 */
        /* node-catalog 要比其它上游宽松得多：它按标签把整个场景的节点数一遍，
         * 企业图 500 节点实测 >1200ms（全局超时），结果恒 fallback、
         * 企业大屏「员工总数」显示「—」；医院图 300 节点刚好没超时，
         * 于是只有企业缺数据——最容易被误判成数据没灌。
         * 给 8 秒：这条慢一点没关系，总比整块 KPI 空着强。 */
        CompletableFuture<JsonNode> nodeCatalogFuture = CompletableFuture.supplyAsync(
                () -> {
                    /* 冷启动会慢得多：Neo4j 与图服务的页缓存都是空的，
                     * 实测热状态 0.74 秒的查询，刚从 down/up 起来时超过 20 秒。
                     * 先给 45 秒兜住冷启动，失败再补一次 10 秒的——
                     * 第二次必然已经热了，等于给「首次访问」留一条退路。
                     * 大屏本身有 60 秒缓存，这一次慢不影响后续。 */
                    JsonNode first = client.getData(props.getGraphBaseUrl(),
                            "/api/graph/admin/node-catalog/stats", sceneId, 45000);
                    if (first != null) {
                        return first;
                    }
                    return client.getData(props.getGraphBaseUrl(),
                            "/api/graph/admin/node-catalog/stats", sceneId, 10000);
                }, pool);

        // allOf 之后统一超时收敛：单路内部已有超时，这里只是防线程池异常导致整体挂死
        CompletableFuture<Void> all = CompletableFuture.allOf(
                userFuture, rankFuture, overviewFuture, realtimeFuture, nodeCatalogFuture);
        /* 整体等待必须覆盖「最慢的那一路」，否则单路设多长都没用。
         *
         * 这里原来是 upstreamTimeoutMs * 2（默认 1200*2=2400ms），
         * 而 node-catalog 单路给了 45 秒——冷启动时整体在 2.4 秒就放弃，
         * 于是三条上游全被判超时、大屏降级。表现是「冷启动后企业 KPI 缺项」，
         * 服务重启一次就好，非常像缓存问题，实际是外层等待太短。
         *
         * 取「单路默认超时的 2 倍」与「node-catalog 的 45 秒」中的较大者，
         * 再留 5 秒收尾。热状态下没人会等这么久——allOf 在所有路完成后立即返回。 */
        long waitMs = Math.max((long) props.getUpstreamTimeoutMs() * 2, 45000L + 5000L);
        try {
            all.get(waitMs, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            // 超时也继续，下面 join 已完成的得到结果、未完成的给 null
        }

        return new UpstreamBundle(joinOrNull(userFuture), joinOrNull(rankFuture),
                joinOrNull(overviewFuture), joinOrNull(realtimeFuture), joinOrNull(nodeCatalogFuture));
    }

    private JsonNode joinOrNull(CompletableFuture<JsonNode> f) {
        if (!f.isDone() || f.isCompletedExceptionally()) {
            return null;
        }
        try {
            return f.join();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 五路结果的容器，null 表示该路不可用。
     *
     * <p>{@code nodeCatalog} 是按图标签的实体计数（{@code byType}），
     * 供非校园场景取「成员总数」——user-service 只有学生口径，跨场景取不到人。
     */
    public record UpstreamBundle(JsonNode user, JsonNode graphRank, JsonNode graphOverview,
                                 JsonNode realtime, JsonNode nodeCatalog) {
    }
}
