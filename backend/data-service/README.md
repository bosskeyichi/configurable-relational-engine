# data-service（:8083）

数据与湖仓服务的 Java 包装层。只做查询与编排，不重复实现湖仓计算：
模拟数据生成在 `data/`、Spark 画像作业在 `spark/`、Flink CDC 在 `flink/`，
本服务读它们的产出（`campus_data` 库的 ODS/元数据表），并在 `lake_job` 里记录触发结果。

依据：`docs/架构设计.md` §2.2、§5；`docs/API契约.md` §3；`docs/数据库设计.md` §4。

## 1. 接口

| 方法 | 路径 | 权限点 | 说明 |
|---|---|---|---|
| GET | `/api/data/overview` | `data:overview:read` | 学生/课程/社团数与四张 ODS 行数，含 `lagSeconds` |
| GET | `/api/data/jobs` | `data:job:read` | 湖仓作业分页（`jobType`、`status` 过滤） |
| POST | `/api/data/jobs/{jobName}/trigger` | `data:job:trigger` | 手动触发/补跑，body `{"bizDate":"yyyy-MM-dd"}` |
| GET | `/api/data/quality/{bizDate}` | `data:quality:read` | 当日 8 项数据质量结果 |
| GET | `/api/data/dict/tables` | `data:dict:read` | 数据字典（8 表白名单，供 AI 注入） |
| GET | `/api/data/ods/counts?tables=a,b` | `data:ods:read` | 指定表行数（表名白名单校验） |
| GET | `/api/data/ods/consume` | `data:ods:read` | 消费流水分页，可按 `studentId` 过滤 |
| GET | `/api/data/ods/students?classId=` | `data:ods:read` | 按班级分页取学生 |
| GET | `/api/data/portrait/readiness/{bizDate}` | `data:portrait:read` | 画像产出就绪度（取 DQ-02 结果） |

统一响应体与错误码来自 `campus-common`（`R` / `ErrorCode`）。鉴权分两层：
网关做 JWT 校验（L1），本服务用 `@PreAuthorize` 校验权限点（L2）。数据范围（L3）不在此过滤——
本服务返回的是全校汇总，只有 ADMIN/TEACHER 可达。

## 2. 关键设计取舍

**表名白名单**：`ods/counts` 这类接口要按表计数，而 SQL 的 `COUNT(*)` 无法参数化表名。
因此表名只能取自 `DataCatalogMapper.KNOWN_TABLES`，请求值不在白名单里直接 10001。
不接受"从前端传表名再拼接"的做法。

**字典不读 information_schema**：`/dict/tables` 返回硬编码的 8 表白名单与列注释，与
`docs/数据库设计.md` §7.3 的 NL2SQL 视图白名单保持一致。若直连 information_schema，
`sys_user`（含口令哈希）与各类日志表会被 AI 看到并可能被生成进 SQL。

**作业触发走外部进程**：`campus.lake.trigger.commands` 配置「作业名 → 命令行」，
Java 侧只负责进程管理（超时强杀、退出码转 lake_job 状态、日志重定向）。
`enabled=false`（默认）时接口返回 50001 并说明替代做法，不假装成功。
同一作业名已有 RUNNING 记录时拒绝（40005），避免 Spark 并发写同一张 Hudi 表。

**lagSeconds 口径**：取「现在 − `ods_consume` 最新业务写入时间」，比 Hudi commit 时间更严格。
Hudi 未接入时仍能给出可信的新鲜度下限。

**画像查询只在本服务做就绪度**：`campus_data` 与 `campus_user` 分库，禁跨库 JOIN。
画像字段查询在 user-service（API §2.3），这里只用 DQ-02 的校验结果回答「画像是否已就绪」。

## 3. 本地自检（无 MySQL / Nacos / Redis）

```bash
MVN='~/.m2/wrapper/dists/apache-maven-3.8.7-bin/1ktonn2lleg549uah6ngl1r74r/apache-maven-3.8.7/bin/mvn.cmd'
JAVA_HOME='$JAVA_HOME' "$MVN" -s backend/maven-settings-aliyun.xml \
  -B -f backend/pom-backend.xml -pl data-service -am clean package -DskipTests

java -Dfile.encoding=UTF-8 -jar backend/data-service/target/data-service-1.0.0.jar \
  --spring.profiles.active=h2selfcheck --server.port=18083
```

`h2selfcheck` 用内存 H2 + `db/h2-schema-data.sql` / `db/h2-data-data.sql` 建表灌种子，
同时关掉 `spring.cloud.discovery` 与 nacos 健康指示器（否则无 Nacos 时 /actuator/health 返回 500）。

请求需带网关注入的身份头（或 `Authorization: Bearer`）：

```bash
curl -s -H "X-User-Id: 1" -H "X-User-Account: admin" -H "X-User-Name: admin" \
     -H "X-User-Roles: ADMIN" -H "X-User-Scope: ALL" \
     -H "X-User-Perms: data:overview:read" \
     http://127.0.0.1:18083/api/data/overview
```

## 4. 配置项

| 配置 | 默认 | 说明 |
|---|---|---|
| `MYSQL_HOST` / `MYSQL_PORT` / `MYSQL_USER` / `MYSQL_PASSWORD` | 127.0.0.1 / 3306 / root / 空 | 连接 `campus_data`，口令只走环境变量 |
| `NACOS_SERVER_ADDR` / `NACOS_NAMESPACE` | 127.0.0.1:8848 / campus | 注册与配置中心 |
| `campus.lake.trigger.enabled` | false | 作业触发总开关 |
| `campus.lake.trigger.commands.<作业名>` | 见 application.yml | 命令行模板，`{bizDate}` 占位 |
| `campus.lake.trigger.log-dir` | logs/lake-jobs | 作业输出日志目录 |
| `campus.lake.trigger.timeout-minutes` | 120 | 单次作业超时，超时强杀并标 FAILED |

## 5. 与 data/ 和 spark/ 的关系

- 读：`ods_student` / `ods_score` / `ods_consume` / `ods_borrow` / `ods_lib_gate` / `ods_club` 等 ODS 表，
  数据由 `data/generator` 生成、`data/generator/loader.py` 装载。
- 读：`lake_job`、`data_quality_report`，由 `spark/jobs/portrait_batch.py` 的 `lake_job.py` 与 DQ 校验写入。
- 写：`lake_job`（仅触发时插入 RUNNING 并回写终态），不改 ODS 与画像表。
- 触发：命令指向 `spark/`、`flink/` 下的作业入口；手动补跑也可直接用 `spark/bin/reprocess.sh`。
