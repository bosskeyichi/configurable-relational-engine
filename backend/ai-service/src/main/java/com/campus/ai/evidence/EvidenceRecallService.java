package com.campus.ai.evidence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 带证据链的语义召回（§104 E2-4）。
 *
 * <h3>这条链路的核心约束：向量只做候选，不做结论</h3>
 * 向量召回给出的是"语义上像"，不是"事实成立"。所以每个候选都必须回溯到一条
 * {@link EvidenceUnit}——有来源、有主体、有时间窗的那条记录。回溯不到的证据直接丢弃，
 * 而不是拿候选的 meta 拼一个看起来像证据的对象补上：那样接口永远有返回，
 * 但返回的是模型与向量互相印证出来的东西，不是系统观测到的事实。
 *
 * <h3>为什么调用方必须传 lookup</h3>
 * 本类不持有存储。召回与取证据原文分属两层，中间隔着一次 IO；
 * 把 lookup 作为参数收进来，等于强制调用方明确"这次从哪取原文"，
 * 而不是让本类悄悄选一个默认数据源。
 */
public class EvidenceRecallService {

    private static final Logger log = LoggerFactory.getLogger(EvidenceRecallService.class);

    private final VectorIndex index;

    public EvidenceRecallService(VectorIndex index) {
        this.index = index;
    }

    /** 一次召回的结果：保留的证据 + 被丢弃的候选与原因。 */
    public record RecallOutcome(
            List<EvidenceUnit> evidences,
            List<Dropped> dropped,
            RetrievalPolicy.Strategy strategy,
            int candidateCount) {

        /** 是否一条证据都没保住。前端据此显示"本回答未引用证据"，不允许静默空着。 */
        public boolean unsupported() {
            return evidences.isEmpty();
        }
    }

    /** 被丢弃的候选。保留原因是为了可归因：召回变少时要能分清是没命中还是没回溯到。 */
    public record Dropped(String refId, double score, String reason) {
    }

    /**
     * 召回并回溯证据。
     *
     * @param query   查询向量；{@code null} 或空表示本场景不走向量
     * @param policy  场景检索策略
     * @param lookup  候选 refId → 证据单元；返回 {@code null} 表示该候选没有可用证据
     */
    public RecallOutcome recall(double[] query,
                                RetrievalPolicy policy,
                                Function<String, EvidenceUnit> lookup) {
        RetrievalPolicy effective = policy == null ? RetrievalPolicy.defaults() : policy;
        if (!effective.usesVector() || query == null || query.length == 0) {
            // 结构化场景：向量层不参与。返回空证据而不是伪造一条"策略未开"的证据。
            return new RecallOutcome(List.of(), List.of(), effective.strategy(), 0);
        }
        List<VectorIndex.Hit> hits = index.search(query, effective.topK(), effective.minScore());
        List<EvidenceUnit> kept = new ArrayList<>();
        List<Dropped> dropped = new ArrayList<>();
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (VectorIndex.Hit hit : hits) {
            // 同一 refId 在索引里重复出现时只保留分数最高的一条，避免同一事实占两个证据位。
            if (seen.put(hit.refId(), Boolean.TRUE) != null) {
                continue;
            }
            EvidenceUnit unit = lookup == null ? null : lookup.apply(hit.refId());
            if (unit == null) {
                dropped.add(new Dropped(hit.refId(), hit.score(), "回溯不到证据单元"));
                log.debug("候选 {} 分数 {} 未回溯到证据，已丢弃", hit.refId(), hit.score());
                continue;
            }
            kept.add(unit);
        }
        return new RecallOutcome(kept, dropped, effective.strategy(), hits.size());
    }
}
