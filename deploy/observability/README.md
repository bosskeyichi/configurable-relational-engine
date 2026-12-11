# deploy/observability · 图服务审计与可观测面板（候选 14）

> 归属：architect｜交付：`docs/第十六轮可观测面板报告.md`
> 目标：写失败、跳过、重复投递一眼能看见，不用翻日志。

## 1. 文件

| 文件 | 作用 |
|---|---|
| `grafana-dashboard-graph-audit.json` | 面板定义（12 块），可版本管理、可 diff |
| `datasource-postgres.yml` | PostgreSQL 数据源（provisioning 格式，口令走环境变量） |
| `dashboard-provider.yml` | 告诉 Grafana 从哪个目录加载面板，禁止 UI 改回写 |
| `docker-compose.observability.yml` | 独立 compose，只起一个 Grafana |
| `.env.example` | 运行时变量样例，不含真实口令 |
| `seed-probe.sql` / `cleanup-probe.sql` | 验证用的造数与清理，全部带 `tenant_id='t12probe'` |
| `verify-dashboard.sh` | 可执行验证：抽出每条面板 SQL，在真实库上跑，造数后必须非空 |
| `expand-queries.mjs` | 把 Grafana 宏替换成具体值的展开器（被验证脚本调用） |

## 2. 为什么是这套设计

**数据源直查 PostgreSQL，不引入中间件。** 要看的四个量——失败、跳过、重复投递、延迟——全在
`event_log` / `graph_sync_log` / `event_dup_count` / `audit_operation` 四张表里。
再套一层 Prometheus 就得先写 exporter 把表翻译成指标，而翻译过程本身就是新的失真源：
「失败率」在表里是逐行事实，在指标里得先约定分母口径，两边一旦不一致，面板与排障就对不上。

**面板禁止 UI 修改（`allowUiUpdates: false`）。** UI 上的改动不会被保存，容器重建即丢；
更麻烦的是线上版本与仓库版本静默漂移，出问题时无法判断看到的面板是哪一份。要改就改 JSON 再重启。

**时间列一律显式转换。** 四张表的时间列都是 `timestamp without time zone`，而 Grafana 的
`$__timeFrom()` 展开出来是 UTC 瞬时（如 `2026-12-05T04:00:00Z`）。把 UTC 瞬时直接和本地墙钟
比较会整体偏 8 小时——实测这条查询返回 0 行，而正确的写法返回 3 行。所以模板统一写成
`(col AT TIME ZONE 'Asia/Shanghai') >= $__timeFrom()`，转换放在列一侧。

**「幂等键重复行数」做成计数而不是空表。** `event_log` 上有 `uk_tenant_event_key` 唯一索引，
「同 eventKey 多次」理论上恒为空。空表在 Grafana 里和「查询写错了」长得一模一样，
而计数 0 是可判定的健康值。这块面板一旦变成非 0，说明唯一约束被绕过或表结构被改过。

**「跳过原因」如实拆分两类来源。** 幂等重复投递有真实持久化（`event_dup_count` 分钟桶，
由 `EventDupCountDao` 每 60 秒刷盘）；回放跳过只在 `audit_operation.detail` 里留了总数
（`skipped=12`），回放工具不落库单条跳过原因。面板把两者分开列，后者标注「仅总数，无原因细分」，
不编造细分。

## 3. 部署

### 3.1 Docker（推荐）

```bash
cd deploy/observability
cp .env.example .env
vim .env                          # 填 GRAFANA_ADMIN_PASSWORD / PG_USER / PG_PASSWORD
docker compose -f docker-compose.observability.yml up -d
docker compose -f docker-compose.observability.yml ps
```

打开 `http://<主机>:3000`，用 `admin` 与 `.env` 里的口令登录。面板在「校园关系引擎」目录下。

PG 不在同一个 compose 网络里时（VM 上的库、或宿主直跑），把 `.env` 的 `OBS_PG_HOST`
改成实际地址，并确保 Grafana 容器能连到它。

### 3.2 已有 Grafana 时只挂面板

不需要起新容器，把两个文件挂进去即可：

```yaml
volumes:
  - ./deploy/observability/datasource-postgres.yml:/etc/grafana/provisioning/datasources/campus-pg.yml:ro
  - ./deploy/observability/dashboard-provider.yml:/etc/grafana/provisioning/dashboards/campus.yml:ro
  - ./deploy/observability/grafana-dashboard-graph-audit.json:/var/lib/grafana/dashboards/grafana-dashboard-graph-audit.json:ro
```

环境变量 `OBS_PG_HOST` / `OBS_PG_PORT` / `PG_USER` / `PG_PASSWORD` 要传进容器，
否则数据源连不上（Grafana 的 provisioning 支持 `$VAR` 插值）。

## 4. 验证

```bash
PG_PASSWORD=... bash deploy/observability/verify-dashboard.sh
```

脚本做四件事：造测试数据 → 从 JSON 抽出全部面板 SQL → 把 Grafana 宏替换成具体值 →
逐条在真实库执行并判定。造数后仍返回 0 行即判 FAIL，因为空结果在面板上就是「No data」，
而「No data」分不清是没异常还是查询写错。

- `--keep` 保留测试数据，方便手工打开面板看效果
- `--no-seed` 只用现有数据，此时允许为空（只验证可执行性）

退出码：`0` 全部通过；`1` 有查询报错或造数后为空；`2` 环境不可用（连不上库、缺 psql、没设口令）。

脚本自身踩过并防住的三个坑写在文件头注释里：管道吞 psql 退出码、`-c` 传中文的编码问题、
多值变量 All 时 `IN ()` 的语法错误。
