# 湖仓一体数据底座（T4b 交付）

> 归属任务：T4b · 湖仓数据工程师（data-lake）
> 依据：`docs/架构设计.md`（ADR-01/02/05/08/17、§5 湖仓数据流、§8 双档）、
>       `docs/数据库设计.md`（§4 campus_data、§11 Hudi 表、§3.2 画像宽表）、
>       `docs/API契约.md`（§2.9 权重、§3.1~3.6 data-service 接口）。
> 评审结论落地：**Q-B 纯模拟 seed=20260101**、**Q-D2 画像权重（Nacos 权威）**、
>               **Q-E 实时 SLA（CDC P95≤60s）**、**Q-E3 失败恢复（checkpoint + 重试 + 补跑）**、
>               **Q-A 规模（2 万学生 / 六类流水表 ≥100 万行）**。

---

## 0. 一图看懂

```text
                      ┌─────────────────────────── 生成层 ───────────────────────────┐
 Python 生成器（seed=20260101）                                                     │
   data/generator/{gen_config,dims,facts,generate,loader}.py                        │
   → data/out/*.csv（560 万行） → LOAD DATA LOCAL INFILE → MySQL campus_data.*      │
                      └───────────────────────────────┬─────────────────────────────┘
                                                      │ binlog(ROW, FULL)
   实时链路（ADR-05）                                  │
   flink/sql/cdc-to-hudi.sql ── Flink CDC ──► Kafka campus.cdc.* ──► Hudi ods_* (COW)
   实测等价物：data/pipeline/cdc_ingest.py（binlog → Kafka/Parquet，输出 P50/P95/P99）
                                                      │
   离线链路（ADR-08）                                  ▼
   spark/jobs/portrait_batch.py ── DWD ──► DWS dws_student_portrait
        └─ 权重：Nacos(campus.portrait.weights) → sys_config 镜像 → 内置默认
                                                      │
   spark/sql/hudi-ddl.sql（Hudi 表）                   │
   datax/job/hudi2mysql_portrait.json（DataX 回写）    ▼
   → MySQL campus_user.student_portrait（T+1，幂等 replace）
```

---

## 1. 目录与文件清单

| 路径 | 作用 |
|---|---|
| `data/generator/gen_config.py` | 全部确认常量：seed、学生数、六类表目标行数、时间轴、原型分布 |
| `data/generator/dims.py` | 维度：12 院系 / 40 专业 / 217 班级 / 800 教师 / 3000 课程 / 300 社团 / 5000 宿舍 |
| `data/generator/facts.py` | 事实：学生 2 万 + 成绩/选课/消费/借阅/入馆/社团/宿舍/荣誉（numpy 向量化） |
| `data/generator/generate.py` | 生成器入口（`--scale lite\|full\|stress`、`--seed`、`--dry-run`、`--verify-repro`、`--load-mysql`） |
| `data/generator/loader.py` | CSV → MySQL 高速装载（LOAD DATA LOCAL INFILE；支持 `--tables` 补跑单表） |
| `data/pipeline/cdc_ingest.py` | CDC 入湖实测：binlog → Kafka/Parquet/JSONL，输出 P50/P95/P99 与 SLA 判定 |
| `deploy/lake/db/10-campus_data.sql` | campus_data + campus_user 建库建表（幂等，18 + 6 张表） |
| `deploy/lake/docker-compose.yml` | 湖仓组件双档 Compose（lite/full，ADR-17）+ 端口/资源预算 |
| `deploy/lake/env.example` | 环境变量模板（**密码只在这里填，禁止硬编码**） |
| `deploy/lake/scripts/init-lake.sh` | 一键初始化：建表 → 生成 → 装载 → 建 bucket → 校验 |
| `deploy/nacos/configs/campus.portrait.weights.json` | **画像权重权威源**（Nacos dataId，可热刷） |
| `spark/conf/sys_config_portrait_weights.json` | 权重**镜像**（Nacos 不可用时的回退，非权威） |
| `spark/jobs/portrait_batch.py` | 画像宽表批处理（sink=local/hudi/mysql；含 8 项数据质量校验） |
| `spark/lib/lake_job.py` | 作业元数据上报（RUNNING/SUCCESS/FAILED + retry_count，Q-E3） |
| `spark/sql/hudi-ddl.sql` | Hudi 10 表 DDL（COW / recordkey / precombine / dt 分区） |
| `spark/bin/run-job.sh` | Spark 运行封装（JDK17+ 的 `-Djava.security.manager=allow`） |
| `spark/bin/reprocess.sh` | 按日期补跑（Q-E3 手动恢复入口） |
| `flink/sql/cdc-to-hudi.sql` | Flink CDC 正式作业（binlog → Kafka → Hudi，checkpoint 60s、EXACTLY_ONCE） |
| `datax/job/hudi2mysql_portrait.json` | DataX 作业：Hudi DWS → MySQL student_portrait |
| `datax/bin/run-datax.sh` | DataX 运行封装（密码走环境变量替换，不落盘明文） |

---

## 2. 快速开始（三档环境）

### 2.1 只在本机验证（无 Docker，最省事）

```bash
pip install -i https://pypi.tuna.tsinghua.edu.cn/simple pymysql pandas numpy pyarrow pyspark==4.3.0
export MYSQL_PASSWORD=***        # 口令只走环境变量，代码/命令里不出现明文
cd data/generator
python generate.py --scale lite --out ../../data/out_lite      # ~62 万行，约 10 秒
python generate.py --scale full --out ../../data/out           # ~563 万行，约 75 秒
python loader.py --out ../../data/out --port 3307              # LOAD DATA，约 4.5 分钟
```

> **口令注入约定（全链路统一）**：`MYSQL_PASSWORD` / `MINIO_ROOT_PASSWORD` 一律由环境变量传入；
> `generate.py` / `loader.py` / `portrait_batch.py` / `init-lake.sh` / `cdc_ingest.py` 全部读环境变量，
> 代码里不保留任何默认口令，密码只从环境注入。

### 2.2 湖仓组件（Ubuntu 虚拟机 / WSL2，Docker Compose）

```bash
cd deploy/lake
cp env.example .env && vi .env         # 填 MYSQL_ROOT_PASSWORD / MINIO_ROOT_PASSWORD
docker compose --profile lite up -d    # MySQL+Redis+MinIO+Kafka+Nacos（约 5 分钟）
docker compose --profile full up -d    # 额外起 Flink JM/TM + Spark Master/Worker + DataX
```

> **lite 档资源**：MySQL 1.5G + Redis 512M + MinIO 512M + Kafka 1G + Nacos 768M ≈ 4.3G，6 核/11G 虚拟机宽裕。

### 2.3 整链路一键

```bash
export MYSQL_PASSWORD=***              # 从 .env 读取，不要写进脚本
bash deploy/lake/scripts/init-lake.sh --lite --scale lite
```

---

## 3. 数据生成（ADR-02 / ADR-01）

### 3.1 可复现性

- **种子**：`seed=20260101`（评审结论 Q-B），所有随机数由 `(SEED, stream_id)` 派生：
  `np.random.default_rng([SEED, 1..8])` / `random.Random(f"{SEED}:{tag}")`。
- 与运行次数、批次大小、机器无关；**同一 seed 两次生成逐字节一致**。
- 自证命令：

  ```bash
  python generate.py --scale lite --verify-repro
  # 输出：成绩前 5000 行指纹 = ... / 二次生成指纹 = ... → 一致
  ```

### 3.2 规模（full 档实测）

| 表 | 行数 | 说明 |
|---|---:|---|
| ods_score | 1,119,000 | 2 万学生 × 8 学期，每门课抽样，`uk_stu_course_term` 天然唯一 |
| ods_course_selection | 1,119,000 | 与成绩一一对应（选课是成绩前置） |
| ods_consume | 1,164,440 | 近 365 天，金额 2 位小数 |
| ods_borrow | 1,050,000 | 借还时间先后正确 |
| ods_lib_gate | 1,000,000 | 门禁入馆 |
| ods_club_member | 80,000 | §4.8 设计值，`uk_club_student` 唯一 |
| ods_dorm_assign | 20,000 | 1 生 1 床位，`uk_student` 唯一 |
| ods_honor | 30,000 | 潜力 honor 分项来源 |
| **合计** | **5,631,809** | 生成耗时 72.8s（本机） |

> **口径说明（重要）**：`ods_club_member` / `ods_dorm_assign` 是**关系型**表，
> 受 `UNIQUE(club_id,student_id)`、`UNIQUE(student_id)` 物理约束，行数上限由「学生数 × 人均关系数」决定。
> 强行造 100 万会让「人均 50 个社团 / 50 张床位」这类业务上不可能的数据进入系统，
> 因此按数据库设计的 8 万 / 2 万落地。`--scale stress` 会放开约束造 100 万，仅用于压测，
> 且需人工确认不用于演示。

### 3.3 学生原型（画像区分度的来源）

6 类原型（学霸/社交/书虫/活跃/普通/预警）按权重抽签，各自在「成绩、消费、借阅、入馆、选课广度、社团」6 维上有强度倍数。
这保证画像宽表的 `potential_score`、`activity_level` 有真实分布，而不是一坨平均值。

```
学霸型 12% ｜ 社交型 13% ｜ 书虫型 15% ｜ 活跃型 15% ｜ 普通型 35% ｜ 预警型 10%
```

### 3.4 DEMO 场景（API §3.5 `scenario=DEMO`）

额外产出 `data/out/demo_low_consume_students.json`：30 名可控「连续 3 日低消费」学生，
供实时预警演示与联调直接用；**不改变主数据分布**。

---

## 4. 入湖链路（ADR-05 / Q-E）

### 4.1 正式链路（虚拟机内，full 档）

```
MySQL binlog(ROW/FULL) ──Flink CDC──► Kafka campus.cdc.{consume,borrow,lib_gate,score}
                                      └──► Hudi ods_*（COW，recordkey=id，precombine=ts，partition=dt）
```

- 作业文件：`flink/sql/cdc-to-hudi.sql`
- 关键参数：`execution.checkpointing.interval=60s`、`EXACTLY_ONCE`、`restart-strategy=fixed-delay(10 次/10s)`、`state.backend=rocksdb`
- 幂等：`recordkey=id` + `precombine=ts` + `dt` 分区 ⇒ 同一行多次变更只保留最新版本。
- 新鲜度证据：Hudi `_hoodie_commit_time` 即 `lagSeconds`（API §3.1）。

### 4.2 本机可实测链路（无需 Kafka/Hudi 集群）

一条命令跑通（推荐，脚本内部并行起监听 + 注入）：

```bash
MYSQL_PASSWORD=*** bash data/pipeline/cdc-e2e.sh --seconds 14 --sink parquet
```

或手动分两个终端：

```bash
# 终端 A：起监听（写 Parquet 到 data/out/cdc/warehouse/ods/<table>/dt=.../）
MYSQL_PASSWORD=*** python data/pipeline/cdc_ingest.py --sink parquet --seconds 16 \
    --report data/out/cdc/report.json

# 终端 B：注入增量（可逆微变更，净变化为 0）
MYSQL_PASSWORD=*** python data/pipeline/inject_increment.py --seconds 10 --rows 5
```

**本机实测结果（2026-11-24，`cdc-e2e.sh` 一键跑，1280 个真实 binlog 事件）**：

```json
{"sink":"parquet","rows":1280,"samples":1280,"windowSec":22,
 "p50":0.555,"p95":1.077,"p99":1.083,"max":1.085,"mean":0.569,"slaP95_60s":true}
```

另一次 14s 单进程采样（261 事件）为 P50 0.531s / P95 1.418s。
产出为按 `dt=yyyy-MM-dd` 分区的 Parquet part 文件，路径
`data/out/cdc/warehouse/ods/<table>/dt=<date>/`，与 Hudi ODS 分区结构一致。

> **两个必须知道的坑（已修复，记录备查）**：
> 1. `BinLogStreamReader(blocking=True)` 在无事件时会无限阻塞在 socket 上（心跳事件被
>    `only_events` 过滤掉），`--seconds` 到点也不会退出。现用定时线程在截止时 `close()`
>    解除阻塞，并把由此抛出的 `ValueError/ReadTimeout` 判定为正常收尾。
> 2. MySQL 对「值未发生变化」的 UPDATE **不写 binlog**（实测 `rowcount=0`、master status 不变）。
>    所以注入脚本必须做**真实微变更**（amount ±0.01 成对、book_name 追加空格后 TRIM），
>    净变化为 0 但每条都产生 binlog ROW 事件。
>
> 延迟口径 = binlog 事件时间戳 → 落盘时刻，比「业务写入 → 可见」更严格；
> 14s 窗口内 P95 = 1.418s，远优于 ADR-05 的 60s SLA。

---

## 5. 画像宽表（ADR-08 / 评审结论 Q-D2）

### 5.1 算法口径（与 `docs/架构设计.md` §4.3 逐字一致）

```text
potential_score = 0.40·score_component + 0.20·borrow_component
                + 0.20·course_breadth_component + 0.10·club_component + 0.10·honor_component

score_component = clamp((Σ(score×credit)/Σ(credit) − 50)/40×100, 0, 100)，挂科每门 −5（下限 0）
borrow_component = clamp(近90天借阅次数/12×100, 0, 100)
course_breadth  = clamp(跨院系选课门数/6×100, 0, 100)
club_component  = clamp(社团数×40 + 干部×20, 0, 100)
honor_component = clamp(国家级 100 + 省级 60 + 校级 30 累加, 0, 100)

activity_raw = 0.35·(近30天消费次数/60) + 0.30·(近90天借阅/12)
             + 0.20·(近30天入馆/20)  + 0.15·(近90天社团/6)
activity_level: ≥0.8 VERY_HIGH / ≥0.6 HIGH / ≥0.4 MEDIUM / ≥0.2 LOW / 其余 VERY_LOW
interest_tags = 借阅 category ∪ 选课门类 ∪ 社团类型 的 Top5
```

### 5.2 权重来源优先级（项目负责人提示词 ③）

1. **Nacos** `dataId=campus.portrait.weights`（**权威**，`@RefreshScope` 热刷，改后下次批处理生效）
2. `spark/conf/sys_config_portrait_weights.json`（**镜像**，仅 Nacos 不可用时回退）
3. 代码内置默认（`DEFAULT_WEIGHTS`，与 ADR-08 v1 一致）

校验与 `PUT /api/admin/portrait/weights` 同一套：`potential` 五项之和必须 = 1.00，否则报 `10001`。
实测日志会打印当前用的是哪一档，例如：

```
[weights] Nacos 拉取失败（URLError: ...），回退 sys_config 镜像
[weights] 来源=sys_config 镜像 .../sys_config_portrait_weights.json version=v1
```

### 5.3 运行

```bash
# 本机（sink=local，落 Parquet+CSV，零外部依赖）
cd spark/jobs
HADOOP_HOME=../conf/hadoop-home python portrait_batch.py --sink local --out-dir ../../data/out/dws

# 回写 MySQL（幂等，可整表重刷）
python portrait_batch.py --sink mysql --mysql-url "jdbc:mysql://127.0.0.1:3307?useSSL=false&allowPublicKeyRetrieval=true"

# 写 Hudi（虚拟机/容器内）
python portrait_batch.py --sink hudi --s3-endpoint http://minio:9000
```

### 5.4 数据质量（8 项，落 `campus_data.data_quality_report`）

| 编码 | 校验项 | 通过口径 |
|---|---|---|
| DQ-01 | 学生总数 | = 20000 |
| DQ-02 | 画像覆盖率 | 画像行数 = 学生数（100%） |
| DQ-03 | 画像主键唯一 | 重复数 = 0 |
| DQ-04 | 潜力分区间 | ⊂ [0, 100] |
| DQ-05 | 成绩分项区间 | ⊂ [0, 100] |
| DQ-06 | 活跃度/标签非空 | 空值数 = 0 |
| DQ-07 | 算法生效 | max(potential) > 0 |
| DQ-08 | 活跃度分档 | 出现 ≥4 档 |

作业退出码：`0` 全通过 / `3` 有失败项（CI 或调度器可直接判定）。

---

## 6. 双档部署（ADR-17 / Q-V）

| 维度 | **full** | **lite** |
|---|---|---|
| MySQL / Redis / MinIO / Kafka / Nacos | ✔ | ✔ |
| Flink JM+TM（CDC 入湖） | ✔ | ✘（用 `cdc_ingest.py` 等价实测） |
| Spark Master/Worker | ✔ | ✘（本机 `local[2]` 跑同一份 `portrait_batch.py`） |
| DataX 容器 | ✔ | ✘（用 `portrait_batch.py --sink mysql` 等价回写） |
| 内存预算 | ≈14G 常驻 | ≈4.3G 常驻 |

- **同一份代码两档通用**：Spark 作业的 `--sink` 就是档位开关，不需要两套脚本。
- 密码统一走 `deploy/lake/.env`（`env.example` 是模板），**Compose/代码/文档里不出现明文**。

---

## 7. 失败恢复（Q-E3）

| 手段 | 落点 |
|---|---|
| Flink checkpoint | `execution.checkpointing.interval=60s`、RocksDB、`RETAIN_ON_CANCELLATION`、`state.checkpoints.dir` |
| Flink 重启策略 | `fixed-delay`，10 次 × 10s |
| Spark 任务级重试 | `spark.task.maxFailures=2` |
| Spark 作业级重试 | 外层调度重跑；`lake_job.retry_count` 记录第几次 |
| 作业状态落库 | `spark/lib/lake_job.py` → `campus_data.lake_job`（RUNNING/SUCCESS/FAILED） |
| 手动补跑 | `bash spark/bin/reprocess.sh --date 2026-11-20` |
| 单表重灌 | `python data/generator/loader.py --tables ods_score` |

> `lake_job` 不可用时作业**不阻断**（只打印告警），保证计算优先。

---

## 8. 已验证事实（本机实测，2026-11-23）

| 项 | 结果 |
|---|---|
| full 档生成 563 万行 | 72.8s，`_manifest.json` 记录 seed/行数/耗时 |
| MySQL 装载 | 17 表 563 万行；`LOAD DATA` 单表 111.9 万行 52.8s |
| 画像作业（**full 数据 563 万行**） | 2 万学生宽表 **18.6s**，**DQ 8 项全部通过** |
| 画像回写 MySQL（sink=mysql） | `campus_user.student_portrait` **20,000 行**，22.7s，幂等整表重刷 |
| 画像分布 | potential ∈ [20.00, 100.00]，均值 59.33；活跃度四档 MEDIUM 14,730 / VERY_LOW 2,599 / LOW 2,501 / HIGH 170 |
| lake_job 元数据 | 2 次 SUCCESS（57.5s / 53.7s，input=output=20,000） |
| Nacos 未启动时 | 自动回退 sys_config 镜像 v1，日志可见 |
| 权重校验 | `potential` 和 ≠ 1.00 时抛 `ValueError`（对应错误码 10001） |

> **DQ-08 口径说明**：20,000 名学生中 `activity_raw` 落在四档（VERY_HIGH 需 ≥0.8，
> 要同时满足 30 天消费 60 笔 + 90 天借阅 12 本 + 30 天入馆 20 次 + 90 天社团活动 6 次），
> 本批数据未产生 VERY_HIGH。这是**数据分布**而非算法缺陷：DQ-08 判定口径为「≥4 档」，四档即通过。
> 若演示需展示 VERY_HIGH，调 `gen_config.PERSONA_PROFILE` 的活跃型倍数后重跑即可。

---

## 9. 与下游的接口约定

| 消费方 | 数据 | 说明 |
|---|---|---|
| user-service | `campus_user.student_portrait` / `portrait_tag` | 画像查询（T+1），`data_as_of` 必须透出 |
| data-service | `campus_data.lake_job` / `data_quality_report` | `GET /api/data/jobs`、`/quality/{bizDate}` 直接查这两张表 |
| realtime-service | `campus.cdc.*` Kafka topic、`warning_event` | 预警判定（ADR-05：连续 3 个自然日 <10.00、同日去重） |
| graph-service | `ods_student/course/club/dorm` | 图导入源（ADR-07：只有 graph-service 写 Neo4j） |
| ai-service | `campus_data` 视图白名单 | NL2SQL 只读视图（ADR-10，详见 `deploy/lake/db/03-views.sql` 规划） |

---

## 10. 已知边界与待跟进

1. **社团活动次数**：数据库无 `club_activity` 表，`activity_raw` 的「近 90 天社团活动次数」
   退化为 `min(社团数×2, 6)`，已在 DQ-08 与本文档标注。若新增活动表，改 `club_agg` 一处即可。
2. **login_count_30d**：`campus_data` 无登录表（登录日志在 `campus_auth.login_log`，禁 NL2SQL），
   当前常量 0，活跃度权重中该分项按 0 计。若产品要「登录活跃」，需在 data-service 增加同步作业。
3. **DataX 需要 Hadoop 3 环境**：`hdfsreader` 读 Hudi Parquet 需 HDFS/S3 客户端；
   lite 档建议直接用 `portrait_batch.py --sink mysql`（等价效果，已验证）。
4. **Hudi sink 未在本机实测**：Windows 本机缺 Hudi 运行的 Hadoop NativeIO 完整环境，
   已按容器/虚拟机设计（`docker-compose.yml` full 档 + `hudi-ddl.sql`）。
   本机可验证的是 `sink=local` 与 `sink=mysql` 两条链路。
5. **MinIO 官方下载源已归档**：`dl.min.io` 返回 410 Gone，改用 `dl.minio.org.cn`（已验证可用）；
   容器内用 `minio/minio` 镜像，不受影响。

---

## 11. 复现验证清单（交付自检）

```bash
# 1) 可复现
python data/generator/generate.py --scale lite --verify-repro

# 2) 行数达标（full）
python data/generator/generate.py --scale full --dry-run

# 3) 建表
mysql -uroot -p < deploy/lake/db/10-campus_data.sql

# 4) 装载
python data/generator/loader.py --out data/out --port 3307

# 5) 画像宽表
cd spark/jobs && python portrait_batch.py --sink local --out-dir ../../data/out/dws

# 6) CDC 实测
python data/pipeline/cdc_ingest.py --sink parquet --seconds 30

# 7) 补跑
bash spark/bin/reprocess.sh --date $(date +%F)
```
