# 可配置关系智能引擎

一套代码服务三个业务域：把「实体 — 关系 — 指标 — 规则 — 术语」抽象成配置内核，换一份 JSON 就能在校园、企业、医院之间切换，不改一行 Java。

[![Java](https://img.shields.io/badge/Java-17-007396?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/17/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.5-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Vue](https://img.shields.io/badge/Vue-3.5-4FC08D?logo=vue.js&logoColor=white)](https://vuejs.org/)
[![Neo4j](https://img.shields.io/badge/Neo4j-5.20-008CC1?logo=neo4j&logoColor=white)](https://neo4j.com/)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

---

## Abstract

Most relationship-analysis systems are rebuilt from scratch for every new industry, even though the technical skeleton — find people through relationships, traverse paths, surface anomalies — rarely changes. This project extracts that skeleton into a **configuration-driven core** and pushes every business difference into declarative JSON.

One codebase serves three business domains. Swapping a scene configuration file switches entity types, relation types, metric weights, alert rules and terminology — **without touching a line of Java**.

| Aspect | Detail |
|---|---|
| **Architecture** | 10 microservices behind a single gateway, Spring Boot 3.2.5 on JDK 17 |
| **Graph layer** | Neo4j 5.20 — three physically isolated instances (992 / 500 / 300 nodes), cross-scene queries return empty by design |
| **Graph algorithms** | PageRank influence ranking, LPA community detection, WCC connected components, common-neighbour recommendation |
| **AI pipeline** | NL2SQL restricted to a read-only replica with single-statement and 5-second guards; GraphRAG citation IDs verified in code rather than trusted from the model; portrait reports read pre-computed views |
| **Data layer** | PostgreSQL 18 + pgvector, Redis, Kafka, MinIO, Hudi / Spark / Flink lakehouse |
| **Deployment** | Docker Compose, 20 containers, single command |
| **Quality** | 646 backend tests, 300 frontend tests, 34-page browser inspection |

The design thesis is narrow: **let configuration own what the business varies, let code own what it does not** — algorithms, storage engines and external adapters stay in code, because a JSON file that claims to define an algorithm is only a harder-to-debug program.

---

## 目录

- [解决什么问题](#解决什么问题)
- [核心设计](#核心设计)
- [快速开始](#快速开始)
- [项目结构](#项目结构)
- [技术栈](#技术栈)
- [质量保障](#质量保障)
- [文档索引](#文档索引)
- [贡献与许可](#贡献与许可)

---

## 解决什么问题

教育、企业、医疗三类系统各自建设，但它们的技术骨架是同一套：在关系里找人、找路径、找异常。每来一个行业就重写一遍「图关系 + 检索 + 预警」，成本随行业数线性增长。

本项目把这个骨架抽成内核，业务差异全部收敛到配置：

- **复用**：三份 JSON 共约 2700 行，实体、关系、指标、规则、术语全部声明式定义
- **隔离**：三个业务域跑在三个独立图实例上，跨场景查询返回空，不是同库不同标签
- **可信**：界面数字是否真读数据源，用扰动观测验证——清空图、看数字是否跟着归零

## 核心设计

### 四层架构

```
接入层   浏览器 + nginx  ──►  gateway :8080（JWT 校验 · 场景注入 · 路由）
                              │
服务层   auth 8081 · user 8082 · data 8083 · graph 8084 · realtime 8085
         ai 8086 · notify 8087 · file 8088 · analytics 8089 · ai-report 8090
                              │
数据层   Neo4j ×3（992/500/300 节点）  PostgreSQL（9 分库 + 5 单库）
         Redis · pgvector · Kafka · MinIO
                              │
编排     Docker Compose 一条命令起 20 个容器
```

客户端只认网关一个端口，下游服务不直接对外。

### 配置驱动

| 配置段 | 驱动什么 |
|---|---|
| `entityTypes` | 有哪些实体、id 前缀、业务键 |
| `relationTypes` | 实体间的边、方向、基数 |
| `attributes` | 属性类型、单位、是否 PII |
| `metrics` / `rules` | 指标公式与预警阈值 |
| `terminology` / `ui` | 术语表与左侧菜单 |

代价是业务约束推到运行期，所以配套写了 `check-scene-packs` 校验脚本进 CI。

### 三个业务域

| 场景 | 实体 | 核心能力 | 图规模 |
|---|---|---|---|
| 校园 | 学生 · 课程 · 社团 · 宿舍 | 选课推荐、学业预警 | 992 节点 / 1795 边 |
| 企业 | 员工 · 部门 · 项目 · 岗位 | 组织架构、协作网络 | 500 / 897 |
| 医院 | 患者 · 医生 · 科室 · 就诊 | 诊疗时间线、排班冲突 | 300 / 358 |

### 关系计算

| 算法 | 用途 |
|---|---|
| PageRank | 课程影响力榜，迭代至收敛 |
| LPA 标签传播 | 社群划分（考研党 / 竞赛党 / 沉默型 / 社交达人） |
| WCC 弱连通分量 | 判断连通性、发现孤岛节点 |
| 共同邻居 | 选课推荐，Cypher 一次 2 跳 |

### AI 链路

三条链路，各管一种不确定性：

| 链路 | 不确定性 | 怎么管 |
|---|---|---|
| NL2SQL | SQL 可能写错 | 只读数据源 + 只允许单条 SELECT + 超时 5 秒 |
| GraphRAG | 引用可能编造 | 模型只标编号，有效性由程序做集合比对 |
| 画像报告 | 数字可能算错 | 读预置视图，不经模型计算 |

共同点是不让模型自证。

---

## 快速开始

### 前置

JDK 17、Docker 24+、Node.js 20+、pnpm 9+

### 一条命令起全栈

```bash
# 1 复制环境变量模板，把 CHANGE_ME 换成真实值
cp deploy/.env.example deploy/.env.full

# 2 起容器
docker compose -f deploy/docker-compose.full.yml --env-file deploy/.env.full up -d

# 3 等 20 个容器全部健康
docker ps --filter health=healthy --format '{{.Names}}' | wc -l   # 期望 20

# 4 灌演示数据（三场景图 + 算法结果）
bash scripts/demo-reset.sh
```

浏览器打开 `http://localhost`。

### 演示账号

| 场景 | 账号 | 说明 |
|---|---|---|
| 校园 · 学生 | 20210001 | 画像、选课推荐、找人帮忙 |
| 企业 · 员工 | 1001 | 组织架构、项目协作网络 |
| 医院 · 医生 | 7001 | 排班、诊疗时间线、冲突检测 |
| 管理员 | admin | 用户权限、三场景数据、操作审计 |

口令由 `deploy/.env.full` 的 `DEMO_PWD_*` 注入，仓库不含明文。

### 前端开发模式

```bash
cd frontend && pnpm install && pnpm run dev
```

### 后端构建

```bash
cd backend && mvn clean install -DskipTests
```

---

## 项目结构

```
├── backend/            10 个微服务 + 3 个公共模块
├── frontend/           Vue 3 前端（用户端 / 管理后台 / 数据大屏）
├── config/engine/      场景配置：三业务域 + 演示数据 + schema
├── deploy/             容器编排、nginx、数据库初始化、Nacos 配置
├── data/               演示数据集（MovieLens 子集，5.9MB）
├── experiments/        判据对照与变体实验脚本
├── scripts/            部署、巡检、数据重置等运维脚本
├── docs/               架构、契约、测试、验收等文档
├── spark/ flink/ datax/ 批处理与实时链路源码
└── projects/           答辩材料的矢量源与截图
```

---

## 技术栈

| 层 | 选型 | 为什么 |
|---|---|---|
| 后端 | Spring Boot 3.2.5 / JDK 17 / MyBatis-Plus / Sentinel | 生态最全，10 服务共用启动与配置约定 |
| 前端 | Vue 3.5 / Vite 5.4 / Element Plus / ECharts / Three.js | 图谱三维渲染与大数据量表格 |
| 图 | Neo4j 5.20 ×3 + Spark GraphX | 多跳遍历，SQL 要 4 次 join 的场景一次指针跳转 |
| 数据 | PostgreSQL 18 + pgvector + Redis + Kafka + MinIO | 一个库同时管业务数据与 1024 维向量 |
| 大数据 | Hudi 0.15 / Spark 3.5 / Flink 1.17 | 湖仓一体，画像宽表日更 |
| AI | Ollama + Qwen 本地部署 | 数据不出本机 |
| 部署 | Docker Compose + Nginx | 单机 20 容器一键起 |

---

## 质量保障

| 层 | 数量 | 跑法 |
|---|---|---|
| 后端单测 | 646 | `cd backend && mvn test` |
| 前端单测 | 303 | `cd frontend && node --test test/*.test.mjs` |
| 浏览器巡检 | 34 页 | `python scripts/e2e-check-pages.py` |

第三层不可省——实测遇到过「接口返回 200 但页面显示无权访问」和「页面能打开但控制台一片 403」，这两类只有真开浏览器才看得见。

---

## 文档索引

| 想找什么 | 去哪里 |
|---|---|
| 系统架构与设计决策 | [docs/架构设计.md](docs/架构设计.md) |
| 接口契约 | [docs/API契约.md](docs/API契约.md) |
| 数据库表结构 | [docs/数据库设计.md](docs/数据库设计.md) |
| 需求模型与角色 | [docs/需求模型.md](docs/需求模型.md) |
| 测试方案与结果 | [docs/测试方案.md](docs/测试方案.md)、[docs/测试报告.md](docs/测试报告.md) |
| 服务拆分与端口 | [docs/微服务拆分说明.md](docs/微服务拆分说明.md) |
| 引擎内核与配置 | [docs/通用引擎架构.md](docs/通用引擎架构.md) |
| 前端设计规范 | [docs/前端设计规范.md](docs/前端设计规范.md) |
| 部署步骤 | [deploy/部署文档.md](deploy/部署文档.md) |

---

## 贡献与许可

欢迎提交 Issue 与 Pull Request，提交前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)。

安全问题请按 [SECURITY.md](SECURITY.md) 私下报告。

本项目采用 [MIT License](LICENSE)。

## 作者

**何世瑜 · He Shiyu**

- GitHub: [@Bosskeyichi](https://github.com/Bosskeyichi)
- 反馈与建议请提交 Issue
