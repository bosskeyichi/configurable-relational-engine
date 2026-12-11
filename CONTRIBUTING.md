# 参与贡献

## 开发环境

| 项目 | 版本 |
|---|---|
| JDK | 17 |
| Maven | 3.8+ |
| Node.js | 20+ |
| pnpm | 9+ |
| Docker | 24+ |

## 本地启动

```bash
# 1 复制环境变量模板并填写真实值
cp deploy/.env.example deploy/.env.full

# 2 起全部容器
docker compose -f deploy/docker-compose.full.yml --env-file deploy/.env.full up -d

# 3 确认 20 个容器全部健康
docker ps --filter health=healthy --format '{{.Names}}' | wc -l

# 4 灌演示数据（含三场景图与算法结果）
bash scripts/demo-reset.sh
```

前端开发：

```bash
cd frontend && pnpm install && pnpm run dev
```

## 提交规范

提交信息用 `type(scope): 摘要` 格式，type 取以下之一：

| type | 用途 |
|---|---|
| feat | 新功能 |
| fix | 缺陷修复 |
| docs | 文档变更 |
| refactor | 重构（不改行为） |
| test | 测试相关 |
| chore | 构建、依赖、杂项 |

示例：

```
feat(graph): 支持按场景切换图数据源
fix(auth): 修正 token 过期后未刷新角色的问题
docs: 补充部署文档的端口说明
```

## 提交前检查

```bash
# 后端单测
cd backend && mvn test

# 前端单测
cd frontend && node --test test/*.test.mjs

# 页面巡检
python scripts/e2e-check-pages.py
```

三项全部通过后再提交。

## 代码约定

- Java 缩进 4 空格，JS/Vue 缩进 2 空格（见 `.editorconfig`）
- 换行符统一 LF（见 `.gitattributes`）
- 密码、令牌一律从环境变量注入，不写进源码或配置默认值
- 新增配置项要同步更新 `deploy/.env.example`

## 分支策略

- `main` 保持可运行
- 功能开发走 `feat/xxx` 分支，合并前跑完三项检查
