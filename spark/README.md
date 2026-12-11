# spark/ —— Spark GraphX 图算法作业（full 档）

> 归属任务：T4c ｜ 依据：`docs/架构设计.md` §5.2（`GraphExportJob` 03:00 / `GraphXRankJob` 03:30）、§6.2

## 1. 依赖拉取（验收要求：国内镜像）

```bash
mvn -s spark/conf/settings.xml -B -f spark/pom.xml -DskipTests package
```

`spark/conf/settings.xml` 已配置阿里云 **public / central / spring-plugin** 三个仓库，`mirrorOf=*` 覆盖全部依赖。

## 2. 作业能力

| 作业 | 类 | 输出 |
|---|---|---|
| PageRank（课程影响力） | `GraphXJob --mode pagerank` | `campus_graph.algo_result(algo_type=PAGERANK)` Top100 |
| 标签传播（学生社群） | `GraphXJob --mode lpa` | `algo_result(LPA)` |
| 连通图（跨专业路径） | `GraphXJob --mode wcc` | `algo_result(WCC)`，只保留 ≥3 人的分量 |
| 全部 | `GraphXJob --mode all` | 以上三者 |

**可复现**：
- PageRank 与 graph-service 内置实现用**同一组参数**（tol=1e-6、resetProb=0.15 即 damping=0.85、迭代 20 次）；
- LPA 的洗牌种子固定 `20260101`，同频取标签最小值——与 JVM 实现规则一致；
- 结果落库前按 `(algo_type, biz_date)` 先删后插，同一天重跑得到同一份结果。

## 3. 提交示例

```bash
# full 档（local 模式，演示机器 32G 内存足够）
spark-submit \
  --master 'local[4]' \
  --driver-memory 2g \
  --class com.campus.graphx.GraphXJob \
  --jars /opt/spark-extra/mysql-connector-j-8.3.0.jar \
  graphx-jobs.jar \
  --mode all \
  --biz-date 2026-01-01 \
  --mysql-url 'jdbc:mysql://mysql:3306' \
  --mysql-user root \
  --mysql-password "$GRAPH_DB_PASSWORD"

# 单独重跑 PageRank（调参演示）
spark-submit ... --mode pagerank --damping 0.85 --iterations 20
```

## 4. 每日调度（架构 §5.2）

```
03:00  GraphExportJob  —— 从 campus_data 导出关系（本作业直接读 MySQL，无需中间 CSV）
03:30  GraphXRankJob   —— spark-submit --mode all
之后   graph-service 的读取接口自动生效（无需重启，结果表驱动）
```

`deploy/scripts/` 中的 `graphx-daily.sh` 封装了上述命令，可挂 cron 或由调度平台触发。

## 5. 与 graph-service 的分工

- **Spark 只写结果表，不写 Neo4j**——Neo4j 的唯一写者始终是 graph-service（ADR-07）；
- lite 档不启动 Spark，由 graph-service 内置引擎产出等价结果（同公式同参数）。
