# scripts/api-smoke · 接口冒烟脚本（T6 / qa）

> 归属：t10 测试与质量保障｜作者：qa｜依据：`docs/测试方案.md`
> **不触碰任何成员代码**，本目录只有测试资产。

## 1. 为什么是 bash 薄壳而不是 pytest/k6

本机没有 Python 测试栈与压测工具，且演示现场需要「能当场跑给人看」。bash + curl 零依赖、可读、失败信息自带请求/响应原文（Bug 报告的原始证据）。**这是取舍，不是能力缺失**，替代方案与理由见 `docs/测试方案.md` §10.1。

## 2. 文件清单

| 文件 | 作用 | 是否改别人代码 |
|---|---|---|
| `env.sh` | **工具链定值的唯一来源**：JDK17 / Maven3.8.7 / BASE_URL / 演示账号 / 国内镜像 | 否 |
| `lib.sh` | 断言库：`assert_http_code`/`assert_post_code`/`assert_nonempty`/`assert_eq`/`record_blocked` | 否 |
| `smoke-health.sh` | 10 个微服务 + Ollama/Nacos 探活，判断环境是否具备跑用例条件 | 否 |
| `smoke-auth.sh` | 网关 + 认证 + 越权（锚点 A1–A5） | 否 |
| `smoke-ai.sh` | NL2SQL 四层校验攻击集 15 条 + 模型状态 + 降级链（锚点 A9–A10） | 否 |
| `run-unit-tests.sh` | 用指定 JDK17 + Maven3.8.7 真实跑 19 个单测，采集 surefire 报告 | 否 |

## 3. 工具链定值（项目负责人实测确认，勿改）

```bash
# 三件套缺一不可：完整绝对路径 + mvn.cmd + 显式 JDK17
JDK   : JAVA_HOME='$JAVA_HOME'   # 必须 17，默认 shell 的 23 会编译失败
Maven : MVN='~/.m2/wrapper/dists/apache-maven-3.8.7-bin/1ktonn2lleg549uah6ngl1r74r/apache-maven-3.8.7/bin/mvn.cmd'
镜像  : ~/.m2/settings.xml 已配阿里云 mirrorOf=*（项目负责人强制要求，不得改回官方源）

# 直接可复制的验证命令（实测输出 Maven 3.8.7 + Java 17.0.17）
MVN='~/.m2/wrapper/dists/apache-maven-3.8.7-bin/1ktonn2lleg549uah6ngl1r74r/apache-maven-3.8.7/bin/mvn.cmd' \
  JAVA_HOME='$JAVA_HOME' "$MVN" -version
```

> `scripts/api-smoke/env.sh` 已内置 `smoke_toolchain_check()`：找不到 Maven 或 JDK 不是 17 时**直接 FATAL 退出**，避免后续步骤出现「假失败」而不是环境问题。

### 3.1 两个已踩过的坑（务必遵守，否则会出现"假失败"）

| 编号 | 现象 | 根因 | 正确做法 |
|---|---|---|---|
| **D-03** | ①直接敲 `mvn` 或 `mvn.cmd` 报 **command not found**；②换成无扩展名的绝对路径 `/c/.../bin/mvn` 跑，在**重定向到文件或放进子 shell** 时必失败：`java.io.FileNotFoundException: \c\Users\...\m2.conf`，exit=100；不重定向则正常 | ①**PATH 里根本没有 mvn**（`command -v mvn` 与 `command -v mvn.cmd` 均为空）；②MSYS 的 bash 版 mvn 在子进程环境里把 `/c/Users/...` 错转成 `\c\Users\...` | **必须用「完整绝对路径 + mvn.cmd + 显式 JDK17」三件套**（见上方 §3 可复制命令）。只换扩展名不补绝对路径仍会找不到命令；只补路径不用 .cmd 仍会在重定向时挂。这不是项目代码问题，别去改 pom |
| **D-04** | `mvn.cmd` 在中文 Windows 下日志是 **GBK**：整文件 `iconv` 转码失败，直接按 UTF-8 读会报 `ERR_INVALID_ENCODING` | Maven 输出编码与 shell 默认编码不一致 | 判定/提取只用 **ASCII 关键字**（`BUILD SUCCESS`、`Tests run:`）+ `grep -a`；只在展示中文错误行时做 best-effort 转码。`run-unit-tests.sh` 已按此实现 |
| **D-05**（qa 实测 2026-11-23） | `pnpm run build` 失败：`[vite:esbuild-transpile] remove ~\AppData\Local\Temp\esbuild-xxx: Access is denied`，但 `vite` 已成功 `3316 modules transformed` | 系统 Temp 目录对该进程无删除权限，esbuild 清理临时文件失败 | **改用项目内临时目录**：`mkdir -p frontend/.tmp-build && TMPDIR="$(pwd)/.tmp-build" TEMP="$(cygpath -w "$(pwd)/.tmp-build")" pnpm run build` → 实测 BUILD SUCCESS（39 assets / 17.76s）。构建完删掉 `.tmp-build` 即可 |
| **D-06**（graph 实测，项目负责人核验） | 改完 Java 代码反复"重新打包"拿到的仍是**旧 jar**，白排查 20 分钟 | `ops_edit_file`（及部分编辑器）保存时**保留原文件 mtime**，Maven 增量编译判定"文件未变"而跳过重编译 | **改完 Java/Scala 必须 clean 全量构建**：`mvn.cmd clean package` / `clean compile`，不要只 `package`；验证 jar 时间戳或 clean 后再跑测试 |

**两个独立聚合器，不能混用**：

- `backend/pom-backend.xml` → api-gateway / auth-service / user-service / campus-common / campus-common-web
- `backend/pom.xml` → realtime-core / realtime-service / ai-service / flink-jobs
- `backend/graph-service/pom.xml` → 独立父 POM，单独构建

## 4. 使用顺序

```bash
# ① 探活：先确认环境
bash scripts/api-smoke/smoke-health.sh

# ② 环境 UP 后跑业务冒烟
bash scripts/api-smoke/smoke-auth.sh
bash scripts/api-smoke/smoke-ai.sh

# ③ 单测（不依赖服务启动，任何时刻可跑）
bash scripts/api-smoke/run-unit-tests.sh            # 全部
bash scripts/api-smoke/run-unit-tests.sh backend    # 只跑网关/认证/用户
bash scripts/api-smoke/run-unit-tests.sh graph      # 只跑图服务

# ④ 前端（独立，不需要后端）
cd frontend && pnpm install --registry=https://registry.npmmirror.com && pnpm run check && pnpm run build
```

## 5. 退出码约定

| 退出码 | 含义 | 报告里的归类 |
|---|---|---|
| 0 | 全部通过 | 通过 |
| 1 | 有用例失败 | **Bug**，按「现象-根因-严重度-修复建议」入报告 |
| 2 | 环境未就绪（服务不可达） | **BLOCKED**，不是失败，不计入通过率 |

> `record_blocked` 是刻意设计的：**「做不了」不得冒充「不用测」**（测试方案 §11）。

## 6. 已知限制（诚实标注）

1. **50 并发压测未实现**：无 k6/JMeter/独立压测环境，当前只能做串行采样求 P95。正式压测需项目负责人协调资源。
2. **Docker compose 部署未覆盖**：集成部署改在 **VMware Ubuntu 虚拟机 `your-vm-host`** 执行（Docker 29.8 + Compose v5.5.1，国内加速已生效，hello-world 实测通；该机 daemon 未注册 docker.service，**不要用 systemctl 管**）。本机脚本不覆盖该链路，待 t9 产出 compose 后单独验证。
3. **账号锁定用例默认跳过**：会真实锁账号 15 分钟影响后续测试，需显式 `--with-lock`。
4. **前端无 Playwright 套件**：以 `pnpm run check`（契约自检）+ `pnpm run build` + 真后端冒烟替代，理由见测试方案 §8。
5. 脚本内的端口与路径均为**本机实测值**，换机器需改 `env.sh` 一处。
6. **模型名必须与 Ollama 完全一致**：`ai-service/application.yml` 用 `AI_PRIMARY`/`AI_FALLBACK` 环境变量，值必须是 `ollama list` 里的**精确名字**（差一个后缀就 404 → 60001）。`smoke-ai.sh` §0 会逐字比对配置名与线上 tags 并直接 FAIL，不要用模糊 grep 掩盖。
