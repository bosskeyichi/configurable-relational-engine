package com.campus.ai.config;

import com.campus.ai.evidence.EvidenceRecallService;
import com.campus.ai.evidence.GraphEvidenceClient;
import com.campus.ai.evidence.GraphNodeCatalogClient;
import com.campus.ai.evidence.OllamaEmbeddingClient;
import com.campus.ai.evidence.PgVectorStore;
import com.campus.ai.evidence.RetrievalPolicy;
import com.campus.ai.evidence.TemporalQaService;
import com.campus.ai.evidence.TemporalQueryPlanner;
import com.campus.ai.evidence.VectorBackfillRunner;
import com.campus.ai.evidence.VectorBackfillService;
import com.campus.ai.evidence.VectorIndex;
import com.campus.ai.llm.ModelRouter;
import com.campus.ai.llm.PromptBuilder;
import com.campus.ai.nlp.NaturalTimeParser;
import com.campus.ai.nlp.RuleBasedTimeParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.ZoneId;

/**
 * 证据链与端到端时序问答的装配（§104 E2-4）。
 *
 * <h3>为什么这些类不用 {@code @Component}</h3>
 * 它们的构造器都是"给我这些依赖，我才知道从哪取数据"的显式形态，没有一个能在容器里凭空构造：
 * {@link GraphEvidenceClient} 需要地址，{@link EvidenceRecallService} 需要索引实例。
 * 把它们标成组件，等于让 Spring 去猜默认值；把猜出来的默认值带进生产，
 * 排查时看到的是一份没人写过的配置。装配集中在这一次，谁连谁一目了然。
 *
 * <h3>为什么向量索引这里是空的</h3>
 * 语义召回的内存索引需要由建图侧灌入向量，本服务当前没有写入入口（回填走的是 pgvector）。
 * 空索引 + {@link RetrievalPolicy#structuredOnly()} 意味着这一轮向量层<b>不参与</b>：
 * 召回返回空而不是返回"看起来像证据"的东西。要真的走向量，得先有 pgvector → 内存索引的装载路径，
 * 那是独立的一步，不能靠这里临时塞几条向量冒充。
 */
@Configuration
public class EvidenceWiringConfig {

    /** 场景默认时区。时间解析与窗口边界都用它，避免同一句问话因 JVM 时区不同给出两个区间。 */
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Bean
    public NaturalTimeParser naturalTimeParser() {
        return new RuleBasedTimeParser();
    }

    @Bean
    public GraphEvidenceClient graphEvidenceClient(AiProperties props, ObjectMapper mapper) {
        return new GraphEvidenceClient(props, mapper);
    }

    @Bean
    public TemporalQueryPlanner temporalQueryPlanner(GraphEvidenceClient client, NaturalTimeParser parser) {
        return new TemporalQueryPlanner(client, parser, ZONE);
    }

    @Bean
    public EvidenceRecallService evidenceRecallService() {
        return new EvidenceRecallService(new VectorIndex());
    }

    @Bean
    public TemporalQaService temporalQaService(TemporalQueryPlanner planner, NaturalTimeParser parser,
                                               EvidenceRecallService recall, ModelRouter modelRouter,
                                               PromptBuilder promptBuilder) {
        return new TemporalQaService(planner, parser, recall, RetrievalPolicy.defaults(),
                modelRouter, promptBuilder, ZONE);
    }

    /**
     * 嵌入客户端。超时给 20s：单条热态 64~85ms，但模型冷启动要几秒，
     * 给太短会让第一次回填整批失败而第二次成功——那种"重跑就好"的故障最难归因。
     */
    @Bean
    public OllamaEmbeddingClient ollamaEmbeddingClient(AiProperties props, ObjectMapper mapper) {
        return new OllamaEmbeddingClient(props, mapper);
    }

    /**
     * pgvector 存取层。
     *
     * <p>用主数据源（{@code campus_ai}）而不是另配一个：{@code evidence_unit} 与
     * {@code graph_node_embedding} 都在这个库里，另配一个只是多一份要维护的连接配置。
     *
     * <p>期望维数取 {@link OllamaEmbeddingClient#DEFAULT_DIMENSION}（本机实测 1024），
     * 与 {@code deploy/db/02-schema-postgres.sql} 的 {@code vector(1024)} 一致。
     * 两者一旦不同，写入会显式抛 {@code DimensionMismatchException} 而不是静默截断。
     */
    @Bean
    public PgVectorStore pgVectorStore(@Qualifier("graphDataSource") javax.sql.DataSource graphDataSource,
                                       @Qualifier("dataSource") javax.sql.DataSource dataSource) {
        return new PgVectorStore(graphDataSource, dataSource, OllamaEmbeddingClient.DEFAULT_DIMENSION);
    }

    @Bean
    public VectorBackfillService vectorBackfillService(OllamaEmbeddingClient embedding,
                                                       PgVectorStore store) {
        return new VectorBackfillService(embedding, store);
    }

    @Bean
    public GraphNodeCatalogClient graphNodeCatalogClient(AiProperties props, ObjectMapper mapper) {
        return new GraphNodeCatalogClient(props, mapper);
    }

    @Bean
    public VectorBackfillRunner vectorBackfillRunner(GraphNodeCatalogClient catalog,
                                                     VectorBackfillService backfill,
                                                     PgVectorStore store) {
        return new VectorBackfillRunner(catalog, backfill, store);
    }
}
