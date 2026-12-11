package com.campus.graph.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * graph-service 全部可调参数（对应 docs/架构设计.md §6 与确认 Q-A 性能上限）。
 */
@ConfigurationProperties(prefix = "graph")
public class GraphProperties {

    private final Neo4j neo4j = new Neo4j();
    private final Query query = new Query();
    private final Algo algo = new Algo();
    private final Sync sync = new Sync();
    private final Recommend recommend = new Recommend();
    private final Schedule schedule = new Schedule();

    public Neo4j getNeo4j() {
        return neo4j;
    }

    public Query getQuery() {
        return query;
    }

    public Algo getAlgo() {
        return algo;
    }

    public Sync getSync() {
        return sync;
    }

    public Recommend getRecommend() {
        return recommend;
    }

    public Schedule getSchedule() {
        return schedule;
    }

    public static class Schedule {
        /** 每日 03:30 兜底重算；full 档由 Spark 接管后可关闭 */
        private boolean enabled = false;
        private String algoCron = "0 30 3 * * ?";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getAlgoCron() {
            return algoCron;
        }

        public void setAlgoCron(String algoCron) {
            this.algoCron = algoCron;
        }
    }

    public static class Neo4j {
        /** bolt://localhost:7687 */
        private String uri = "bolt://localhost:7687";
        /**
         * 分场景实例地址：{@code scene-uris.campus} / {@code .enterprise} / {@code .hospital}。
         *
         * <p>为空时按单实例运行（行为与改造前一致）；配了就每个场景连自己的库，
         * 隔离是结构性的——校园的查询物理上读不到企业的节点。
         *
         * <p>Neo4j Community 版不支持多 database，分实例是这个版本下唯一的物理隔离手段。
         */
        private java.util.Map<String, String> sceneUris = new java.util.LinkedHashMap<>();
        private String username = "neo4j";
        private String password;
        /** 连接池上限，单机部署够用 */
        private int maxConnectionPoolSize = 20;
        /** 图 2 跳查询 ≤1s（Q-A），留 100ms 余量后整体超时 */
        private long queryTimeoutMs = 1200;

        public String getUri() {
            return uri;
        }

        public void setUri(String uri) {
            this.uri = uri;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public java.util.Map<String, String> getSceneUris() {
            return sceneUris;
        }

        public void setSceneUris(java.util.Map<String, String> sceneUris) {
            this.sceneUris = sceneUris;
        }

        public int getMaxConnectionPoolSize() {
            return maxConnectionPoolSize;
        }

        public void setMaxConnectionPoolSize(int maxConnectionPoolSize) {
            this.maxConnectionPoolSize = maxConnectionPoolSize;
        }

        public long getQueryTimeoutMs() {
            return queryTimeoutMs;
        }

        public void setQueryTimeoutMs(long queryTimeoutMs) {
            this.queryTimeoutMs = queryTimeoutMs;
        }
    }

    public static class Query {
        /** ADR-01：深度上限 2，超过直接拒绝（错误码 10001） */
        private int maxDepth = 2;
        /** ADR-01：limit 上限 500 */
        private int maxLimit = 500;
        private int defaultLimit = 200;
        /** 子图节点硬上限，防图爆炸 */
        private int maxNodes = 5000;

        /**
         * 跨场景联合查询的累计节点上限（契约 §4.17）。
         *
         * <p>单场景的 limit 管不住总量：五个场景各 500 节点，一次请求就是 2500 个节点，
         * 而 ADR-01 的红线是"2 跳查询 ≤1s"。1000 是「五个场景各 200 左右」的量级，
         * 与默认 limit 对齐，超过即停止后续场景并如实标 partial。
         */
        private int crossSceneMaxNodes = 1000;

        /**
         * 跨场景联合查询的总耗时上限（毫秒）。
         *
         * <p>2s 是单场景 1s 红线的两倍：跨场景本来就比单场景慢，但不应慢到把网关拖住。
         * 触顶停止后续场景并标 partial，不返回超时错误——已查到的部分对运维仍然有用。
         */
        private long crossSceneTimeoutMs = 2000;

        public int getMaxDepth() {
            return maxDepth;
        }

        public void setMaxDepth(int maxDepth) {
            this.maxDepth = maxDepth;
        }

        public int getMaxLimit() {
            return maxLimit;
        }

        public void setMaxLimit(int maxLimit) {
            this.maxLimit = maxLimit;
        }

        public int getDefaultLimit() {
            return defaultLimit;
        }

        public void setDefaultLimit(int defaultLimit) {
            this.defaultLimit = defaultLimit;
        }

        public int getMaxNodes() {
            return maxNodes;
        }

        public int getCrossSceneMaxNodes() {
            return crossSceneMaxNodes;
        }

        public void setCrossSceneMaxNodes(int crossSceneMaxNodes) {
            this.crossSceneMaxNodes = crossSceneMaxNodes;
        }

        public long getCrossSceneTimeoutMs() {
            return crossSceneTimeoutMs;
        }

        public void setCrossSceneTimeoutMs(long crossSceneTimeoutMs) {
            this.crossSceneTimeoutMs = crossSceneTimeoutMs;
        }

        public void setMaxNodes(int maxNodes) {
            this.maxNodes = maxNodes;
        }
    }

    public static class Algo {
        /** PageRank 迭代 20 次、阻尼 0.85（架构 §6.2） */
        private int pagerankIterations = 20;
        private double pagerankDamping = 0.85;
        private double pagerankTolerance = 1.0e-6;
        /** 标签传播最大迭代 10 次（架构 §6.2） */
        private int lpaMaxIterations = 10;
        private long lpaSeed = 20260101L;
        /** WCC 只取 TAKES 边（架构 §6.2） */
        private boolean wccEnabled = true;
        /** PageRank 落库 Top N */
        private int pagerankTopN = 100;
        /** full=spark（由 spark 作业写入后仅做校验），lite=local（内置等价引擎） */
        private String engine = "local";

        public int getPagerankIterations() {
            return pagerankIterations;
        }

        public void setPagerankIterations(int pagerankIterations) {
            this.pagerankIterations = pagerankIterations;
        }

        public double getPagerankDamping() {
            return pagerankDamping;
        }

        public void setPagerankDamping(double pagerankDamping) {
            this.pagerankDamping = pagerankDamping;
        }

        public double getPagerankTolerance() {
            return pagerankTolerance;
        }

        public void setPagerankTolerance(double pagerankTolerance) {
            this.pagerankTolerance = pagerankTolerance;
        }

        public int getLpaMaxIterations() {
            return lpaMaxIterations;
        }

        public void setLpaMaxIterations(int lpaMaxIterations) {
            this.lpaMaxIterations = lpaMaxIterations;
        }

        public long getLpaSeed() {
            return lpaSeed;
        }

        public void setLpaSeed(long lpaSeed) {
            this.lpaSeed = lpaSeed;
        }

        public boolean isWccEnabled() {
            return wccEnabled;
        }

        public void setWccEnabled(boolean wccEnabled) {
            this.wccEnabled = wccEnabled;
        }

        public int getPagerankTopN() {
            return pagerankTopN;
        }

        public void setPagerankTopN(int pagerankTopN) {
            this.pagerankTopN = pagerankTopN;
        }

        public String getEngine() {
            return engine;
        }

        public void setEngine(String engine) {
            this.engine = engine;
        }
    }

    public static class Sync {
        /**
         * 内部接口 {@code X-Internal-Token} 校验值，只从环境变量 {@code GRAPH_INTERNAL_TOKEN} 注入。
         *
         * <p>默认空串而不是写一个可用字面量：留默认值等于把令牌提交进仓库，
         * 而且运维会以为"不配置也能跑"。空串的语义是"没配置就一律拒绝"，安全侧默认失败。
         * 测试 profile 在 {@code application-test.yml} 里显式声明自己的值。
         */
        private String internalToken = "";
        /** Kafka topic，见架构 §3.2 */
        private String topic = "campus.graph.sync";
        /** 批量写入 UNWIND 批大小 */
        private int batchSize = 1000;
        /** 单条同步最多携带的边数，防滥用 */
        private int maxEdgesPerMessage = 200;
        /** 是否启用 Kafka 监听；本机无 Kafka 时默认关闭，避免启动失败 */
        private boolean enabled = false;
        private String group = "graph-service-sync";

        public String getInternalToken() {
            return internalToken;
        }

        public void setInternalToken(String internalToken) {
            this.internalToken = internalToken;
        }

        public String getTopic() {
            return topic;
        }

        public void setTopic(String topic) {
            this.topic = topic;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getGroup() {
            return group;
        }

        public void setGroup(String group) {
            this.group = group;
        }

        public int getMaxEdgesPerMessage() {
            return maxEdgesPerMessage;
        }

        public void setMaxEdgesPerMessage(int maxEdgesPerMessage) {
            this.maxEdgesPerMessage = maxEdgesPerMessage;
        }
    }

    public static class Recommend {
        /** 相似同学池大小（架构 §6.3 第 1 步：取 50 人） */
        private int similarPoolSize = 50;
        /** 相似同学判定：共同课程数下限 */
        private int minSharedCourses = 2;
        /** 推荐条数上限 */
        private int maxTop = 50;
        private int defaultTop = 10;

        public int getSimilarPoolSize() {
            return similarPoolSize;
        }

        public void setSimilarPoolSize(int similarPoolSize) {
            this.similarPoolSize = similarPoolSize;
        }

        public int getMinSharedCourses() {
            return minSharedCourses;
        }

        public void setMinSharedCourses(int minSharedCourses) {
            this.minSharedCourses = minSharedCourses;
        }

        public int getMaxTop() {
            return maxTop;
        }

        public void setMaxTop(int maxTop) {
            this.maxTop = maxTop;
        }

        public int getDefaultTop() {
            return defaultTop;
        }

        public void setDefaultTop(int defaultTop) {
            this.defaultTop = defaultTop;
        }
    }
}
