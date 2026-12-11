# graph-service（图计算与推荐服务）

> 端口 **8084** ｜ 数据库 `campus_graph` ｜ 图库 **Neo4j（本服务是唯一写者）**
> 对应任务：T4c 图计算与推荐 ｜ 需求来源：`docs/架构设计.md` §6、`docs/API契约.md` §4、`docs/数据库设计.md` §5/§12

---

## 1. 这个服务解决什么

把"学生—课程—教师—社团—宿舍—院系"六类实体的多维关系建成属性图，跑三种图算法，
并把结果反哺画像与推荐：

| 能力 | 算法 | 落库位置 | 前端消费 |
|---|---|---|---|
| 课程/社团影响力 | **PageRank**（20 次迭代、阻尼 0.85） | `algo_result(PAGERANK)` | 大屏「热门课程榜」+ G6 节点大小 |
| 社群发现 | **标签传播 LPA**（最多 10 轮、seed 20260101） | `algo_result(LPA)` + `community_label` | 学生画像 `community_label` + 大屏社群分布 |
| 跨专业关联 | **连通图 WCC**（只取 TAKES 边） | `algo_result(WCC)` | 「跨专业选课关联路径」可视化 |
| 相似兴趣推荐 | 图推荐（非协同过滤） | 实时计算 | 课程/社团推荐卡片 |

---

## 2. 关键设计决策（都有出处，演示可直接引用）

### 2.1 Neo4j 唯一写者（评审结论 Q-D1 / ADR-07）
- 本服务是**唯一**能写 Neo4j 的进程，其他微服务只能：
  1. 发 Kafka `campus.graph.sync`（推荐，异步）；
  2. 调内部 `POST /api/graph/sync`（仅运维补数，需 `X-Internal-Token`，网关阻断外部访问）。
- 落地证据：`GraphSyncService` 是所有写入的必经闸门；`Neo4jGraphStore` 无任何对外写方法暴露给其他服务的调用路径。

### 2.2 图查询性能红线（评审结论 Q-A / ADR-01）
- **depth ≤ 2、limit ≤ 500**：
  - depth > 2 **直接拒绝**（错误码 **10001**），而不是静默截断——避免前端误以为拿到全图；
  - limit > 500 **收敛到 500** 并在 `stats.limitClamped` 标记。
- Neo4j 侧 depth 只拼接 1 或 2（枚举常量，不拼接外部字符串），limit 走参数。
- 慢查询（>1s）打 WARN 日志，用于演示时的性能取证。

### 2.3 算法可复现（项目负责人审查标准）
- 三个算法实现在 `com.campus.graph.algorithm` 包内，**不依赖 Neo4j 与 Spark**，纯内存图输入；
- 同输入 + 同参数 + 同 seed → 逐位相同结果，单测 `GraphAlgorithmTest` 直接断言；
- Neo4j 写入按 `(algo_type, biz_date)` 先删后插，重跑得到同一份结果。

### 2.4 双档部署（ADR-17）
| 档位 | 图算法执行 | 说明 |
|---|---|---|
| `full` | Spark GraphX 作业（`spark/`），每日 03:00 导出、03:30 计算 | 结果写 `algo_result`，本服务只读 |
| `lite` | 本服务 JVM 内置引擎（同公式同参数），手动/定时预生成 | 无需 Spark，前端无感 |

两条路径的公式与参数**完全一致**，可以互相对拍验证。

---

## 3. 接口清单（与 `docs/API契约.md` §4 逐字对齐）

| # | 方法 | 路径 | 说明 | 错误码 |
|---|---|---|---|---|
| 4.1 | GET | `/api/graph/graph` | 子图查询，返回 `{nodes, edges, stats, g6}` | 10001、40002 |
| 4.2 | GET | `/api/graph/student/{studentId}/tags` | 学生社群标签 + 连通度 | 60004 |
| 4.3 | GET | `/api/graph/rank/courses` | 课程影响力榜（PageRank） | 60004 |
| 4.4 | GET | `/api/graph/communities` | 社群分布（LPA） | 60004 |
| 4.5 | GET | `/api/graph/recommend/courses` | 图推荐 · 课程 | 40002、60004 |
| 4.6 | GET | `/api/graph/recommend/clubs` | 图推荐 · 社团 | 40002、60004 |
| 4.7 | POST | `/api/graph/sync` | 内部同步（需 `X-Internal-Token`） | 30003、40001 |
| — | GET | `/api/graph/overview` | 图规模概览（大屏 graphSummary） | — |
| — | POST | `/api/graph/algo/pagerank|lpa|wcc` | 手动触发算法（演示/补跑） | 60004 |

**G6 数据格式**：`/api/graph/graph` 的 `data.g6` 可直接喂给 AntV G6：

```js
const { nodes, edges, layout } = res.data.g6
graph.data({ nodes, edges })
graph.render()
graph.layout(layout.type)   // 节点 ≤120 用 force，更多用 concentric
```

节点 `style.size` 会按 PageRank 值放大（大屏「节点大小反映影响力」）。

---

## 4. 本地运行

```bash
# 1) 依赖走阿里云镜像（验收要求）
mvn -s spark/conf/settings.xml -B clean package

# 2) 单测（不依赖外部中间件）
mvn test

# 3) 本地演示：lite 档一条命令（H2 内存库 + 内存图 + 自动建表 + 关 Kafka + 排除 Neo4j）
export GRAPH_INTERNAL_TOKEN='<本地自定义口令>'
java -jar target/graph-service.jar --spring.profiles.active=lite

# 4) 生产模式（接 Neo4j + MySQL + Kafka）
export NEO4J_URI=bolt://localhost:7687 NEO4J_USER=neo4j NEO4J_PASSWORD=$NEO4J_PASSWORD
export GRAPH_DB_URL='jdbc:mysql://localhost:3306/campus_graph?serverTimezone=Asia/Shanghai'
export GRAPH_SYNC_ENABLED=true
java -jar target/graph-service.jar -Dloader.path=...
```

### 4.1 lite 档：本机无 Neo4j / MySQL / Kafka 时的演示启动

`src/main/resources/application-lite.yml` 把下面五项固化成一个 profile，启动时不需要再手工覆盖参数：

| 固化项 | 取值 | 为什么 |
|---|---|---|
| 数据源 | `jdbc:h2:mem:campus_graph;MODE=MySQL` | 算法结果与审计要落库；`MODE=MySQL` 让 SQL 不必为本地另写一套 |
| 图存储 | `graph.store=memory` | 不连 Neo4j，`InMemoryGraphStore` 直接承接灌图与算法 |
| 建表 | `spring.sql.init.mode=always` | 默认档是 `never`（生产由 DBA 建表），本地不建表则审计查询全 500 |
| Kafka | `graph.sync.enabled=false`、`graph.schedule.enabled=false` | 没有 broker 时关闭监听与定时同步，避免启动阶段反复重连 |
| Neo4j 自动配置 | 排除 `Neo4jAutoConfiguration` 等三项 | 不排除时其 health indicator 会去连 7687，连不上就把整体判 DOWN，`/actuator/health` 返回 503 |

```bash
export GRAPH_INTERNAL_TOKEN='<本地自定义口令>'
java -jar target/graph-service.jar --spring.profiles.active=lite
```

启动日志出现 `The following 1 profile is active: "lite"` 与 `Started GraphServiceApplication in ... seconds` 即为起来（实测约 5.5 秒）。

**本机验证**（服务起来后按序执行；第 2 步的 `$GRAPH_INTERNAL_TOKEN` 要求与启动命令在同一个 shell 里 export 过，换新终端会取到空值并返回 30003）：

```bash
# 1) 探活：应为 UP，components 只有 db(H2)/diskSpace/ping，没有 neo4j 一项
curl -s http://localhost:8084/actuator/health

# 2) 灌演示图（内部接口，必须带令牌；不带返回 30003）
curl -s -X POST 'http://localhost:8084/api/graph/admin/demo?studentCount=200' \
  -H "X-Internal-Token: $GRAPH_INTERNAL_TOKEN"

# 3) 跑 PageRank，engine 应为 local
curl -s -X POST http://localhost:8084/api/graph/algo/pagerank

# 4) 读结果：非空榜单说明算法结果已落库
curl -s 'http://localhost:8084/api/graph/rank/courses?top=3'

# 5) 查询红线：depth=3 必须返回 10001（不是静默截断）
curl -s 'http://localhost:8084/api/graph/graph?centerType=STUDENT&centerId=20210001&depth=3'
```

`/api/graph/admin/**` 与 `/api/graph/sync` 走 `X-Internal-Token` 或 ADMIN 角色双通道；令牌只从环境变量 `GRAPH_INTERNAL_TOKEN` 注入，仓库不留默认值，未配置时一律 30003。完整自检脚本见 `scripts/verify.sh`，它覆盖健康、2 跳性能、深度拒绝、limit 收敛、G6 结构与无令牌拒绝。

**Neo4j 初始化**（一次性）：

```bash
docker exec -i campus-neo4j cypher-shell -u neo4j -p "$NEO4J_PASSWORD" < deploy/neo4j/01-constraints.cypher
```

---

## 5. 全量图导入（六类实体 + 八类关系）

`GraphBulkLoadService.importDataset(GraphDataset)` 是统一入口，导入顺序固定：
院系 → 专业 → 学生 → 教师 → 课程 → 社团 → 宿舍 → 关系，
保证写边时两端节点已存在（Neo4j MATCH 语义要求）。

| 节点 | 数量级 | | 关系 | 规模 |
|---|---|---|---|---|
| Student | 20000 | | TAKES | 60 万 |
| Course | 3000 | | TEACHES | 3000 |
| Teacher | 800 | | JOINS | 8 万 |
| Club | 300 | | LIVES_IN | 2 万 |
| Dorm | 5000 | | ROOMMATE | 6 万 |
| Dept / Major | 20 / 120 | | BELONGS_TO / IN_DEPT / PREREQUISITE | 2 万 / 3800 / 1200 |

---

## 6. 测试与验证

```bash
mvn clean test
```

| 测试类 | 覆盖点 |
|---|---|
| `GraphAlgorithmTest` (5) | PageRank 排序正确性与归一化、**可复现**；LPA 两个团分到不同社群、同 seed 一致；WCC 连通性与编号稳定 |
| `InMemoryGraphStoreTest` (7) | 节点幂等、孤儿边拒绝、depth 语义、limit 截断标记、40002、快照属性、删除级联 |
| `GraphSyncServiceTest` (6) | 白名单拒绝（40001）、边数上限、**eventId 幂等**、失败也审计、DELETE |
| `GraphRecommendServiceTest` (4) | 相似同学→差集→加权→过滤、已选不重推、top 归一化、社团同逻辑 |
| `GraphServiceSmokeTest` (11) | **端到端**：真实启动 Spring，走 HTTP 验证 §4 全部接口、10001/30003/40001/40002 错误码、G6 结构 |

实测：`Tests run: 33, Failures: 0, Errors: 0`。

---

## 7. 与 Spark GraphX 的关系

`spark/` 是 full 档的 GraphX 作业，两者对拍关系：

| | graph-service 内置 | Spark GraphX |
|---|---|---|
| PageRank | PR = (1-d)/N + d·Σ PR(q)/outDeg(q)，d=0.85，20 轮 | `graph.pageRank(tol=1e-6, resetProb=0.15)`——数学等价 |
| LPA | 洗牌种子 20260101 + 同频取字典序最小 | 同一规则用 Pregel 实现 |
| WCC | 并查集，按最小节点 id 编号 | `graph.connectedComponents()` |

提交作业见 `spark/README.md`。
