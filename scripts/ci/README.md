# scripts/ci · CI 门禁（O-1）

> 归属：O-1「qa 实测法进 CI 门禁」｜依据：`MEMORY.md` §81 优化项 O-1、§82 批次 A
> 本目录只有门禁脚本，不改任何业务代码。

## 1. 为什么要有它

此前「能不能放行」靠人工按清单逐条敲命令：单测、I-1 数据真实性审计、浏览器逐页实走。
命令散在文档里，漏跑一条看不出来，放行结论实际挂在执行者的记忆上。
`gate.sh` 把这四类验证固化成一条命令，任一阶段失败即整体非零退出，作为发版阻断点。

## 2. 五个阶段

| 阶段 | 做什么 | 失败含义 |
|---|---|---|
| `preflight` | 工具链自检：JDK17 / Maven / 前端依赖 / Playwright 浏览器 | 环境不完整 |
| `tracking` | 源文件纳管自检：源码是否被 `.gitignore` 吞掉、构建必需文件是否被跟踪、有无调试输出与明文密钥、部署脚本是否写死绝对路径（`check-source-tracking.mjs`） | 源码没进版本管理 |
| `wiring` | 能力-接线一致性审计：后端声明的端点有没有调用方（§104 E3-1，`check-capability-wiring.mjs`） | 新增了没人调用的端点 |
| `unit` | 后端单测，真实跑 surefire 报告（`run-unit-tests.sh`） | 代码缺陷 |
| `audit` | I-1 数据真实性审计：页面聚合值 vs 后端真值、扰动跟随、降级显式标注、鉴权口径（`audit-data-truth.sh`） | 常量冒充 / 静默降级 |
| `ui` | 浏览器逐页实走：按角色打开各页，控制台零错误、期望形态成立（`check-ui.mjs`） | 页面白屏 / 运行时报错 |

## 3. 用法

```bash
bash scripts/ci/gate.sh                  # 全量
bash scripts/ci/gate.sh --only=unit      # 只跑指定阶段（逗号分隔）
bash scripts/ci/gate.sh --skip=ui        # 跳过指定阶段
bash scripts/ci/gate.sh --fail-fast      # 首个失败立即停
bash scripts/ci/gate.sh --json           # 机器可读汇总（CI 采集用）
bash scripts/ci/gate.sh --list           # 列出阶段
```

退出码：`0` 放行；`1` 有阶段失败（产品缺陷）；`2` 有阶段因环境未就绪无法执行（同样不放行，但与产品缺陷区分）。

**为什么失败后默认仍跑完所有阶段**：门禁的价值是一次给出全部证据。遇到第一个失败就退出，
会让人为了看下一个问题反复重跑。需要本地快速反馈时用 `--fail-fast`。

## 4. 关键设计：FAIL 与 BLOCK 必须分开

这是本门禁最容易被写错、也最容易骗过自己的地方。

- **FAIL** = 产品有问题（单测红了、页面白屏、大屏数值与后端不一致）。
- **BLOCK** = 环境没就绪（服务没起、浏览器版本不对），**不是产品缺陷**。

如果把环境问题记成 FAIL，门禁会天天误报，最后没人信它；
如果反过来把产品问题记成 BLOCK，门禁就失去阻断能力。两者混为一谈，门禁等于没有。

因此每个阶段在跑之前先探前置：

| 阶段 | 前置条件 | 不满足时 |
|---|---|---|
| `tracking` | node + git 可用 | BLOCK |
| `unit` | JDK17 + Maven 可用 | BLOCK |
| `audit` | `auth-service` `/actuator/health` 返回 **200** | BLOCK |
| `ui` | 前端可访问 + 网关可访问 + **完整 chrome**（`chromium-<rev>/chrome-win64/chrome.exe`）可执行 | BLOCK |

> **UI 阶段默认用完整 chrome，不用 headless shell。** playwright 的 `chromium.executablePath()`
> 默认指向 `chromium_headless_shell-<rev>/chrome-headless-shell.exe`，那是精简外壳，缺部分真实渲染能力。
> UI 门禁验证的是「页面在真实浏览器里能开、控制台零错误」，用外壳跑出的通过不等同于真实浏览器通过——
> 那会把门禁结论放宽。因此 `gate.sh` 自己解析完整 chrome 并导出 `UI_CHROMIUM`，缺了记 BLOCK（退出码 2），
> 不放宽断言、不降级到外壳。
>