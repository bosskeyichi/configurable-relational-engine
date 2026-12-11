# deploy/ 目录说明（T3 交付给 T4b/T5 的落盘约定）

本目录由 T3（架构与契约设计）规划，**具体文件由 T4b/T5 实现**。

## 规划的目录结构

```text
deploy/
├── docker-compose.yml           # 含 profiles: full / lite（ADR-17）
├── .env                         # 端口与密码集中配置（对应源码文档 §8.2 端口表）
├── db/
│   ├── 01-schema.sql            # 10 库 50 表（依据 docs/数据库设计.md）
│   ├── 02-dict.sql              # 字典/角色/权限点/预警规则初始数据
│   ├── 03-views.sql             # 8 个 NL2SQL 白名单只读视图（ADR-10）
│   └── 04-demo-user.sql         # 4 个演示账号（学生/教师/辅导员/管理员）
├── neo4j/
│   └── 01-constraints.cypher    # 图约束与索引（依据 docs/数据库设计.md §12.3）
├── nacos/
│   └── configs/                 # 各服务 yaml + 画像权重 + 网关鉴权规则
└── scripts/
    ├── init-all.sh              # 一键初始化
    ├── health-check.sh          # 健康检查
    └── measure-peak.sh          # 内存/显存峰值实测（演示前必跑，确认 Q-V）
```

## 归属

| 文件 | 归属任务 |
|---|---|
| docker-compose.yml、.env、scripts/* | T5 集成联调（backend） |
| db/01-schema.sql、02-dict.sql、03-views.sql、04-demo-user.sql | T4a（backend）按 docs/数据库设计.md 生成 |
| neo4j/01-constraints.cypher | T4c（graph） |
| nacos/configs/* | T4a 建骨架，各服务补自己的 |

## 约束

- 端口必须与 `docs/架构设计.md` §8.2 端口预算表一致，集中写在 `.env`。
- full/lite 两档必须都能 `docker compose --profile <档> up -d` 起来。
- 任何偏差须走 `docs/架构设计.md` §11 契约变更记录 CC-00x。
