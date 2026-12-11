# 个人关系智能引擎 · Vue3 前端

> 任务：T4e 前端三大模块｜负责人：frontend｜上游契约：`docs/API契约.md` v1.0（frozen）+ `docs/架构设计.md` 18 条 ADR
> 技术栈：Vue 3.5 + Vite 5 + Element Plus 2.8 + ECharts 5.5 + AntV G6 4.8 + Pinia 2 + Axios + WebSocket

---

## 1. 快速开始

```bash
cd frontend
pnpm install
pnpm run dev         # http://localhost:5173  （默认连 /api → api-gateway:8080）
```

**三种数据模式**（`.env` 中 `VITE_DATA_MODE`，默认 `real`）：

| 模式 | 行为 | 适用场景 |
|---|---|---|
| `real`（默认） | 只走真实接口，失败即报错 | 日常开发、联调、接口测试（qa 第十一轮 U-03：默认降级会掩盖后端故障） |
| `auto` | 先请求真实接口；后端未启动时自动降级固定种子演示数据，右下角显示「演示数据」角标，后端恢复后角标自动消失（U-02） | 无后端的独立演示 |

> 大屏消费后端 `sources`（real/fallback）与 `derivedBlocks`（推演块）：上游不可用的板块显示占位符并标注降级，推演曲线带「推演」标（S-01/S-03 口径）。
| `mock` | 完全不发请求 | 纯前端验收 |

**演示账号已移除（§80）**：登录页不提供演示账号、密码填充或 `?auto=` 自动登录入口，账号一律手工输入。

```bash
pnpm run build       # 产物 dist/
pnpm run preview     # http://localhost:4173
pnpm run check       # 契约自检（无需后端，可接 CI）
pnpm run check:scene # 场景面板自检：演示数据与 config/engine 配置一致性
```

### 局域网多设备访问（开发机）

默认 `pnpm run dev` 只绑 `127.0.0.1`，**只有本机能打开**。要让手机或另一台电脑访问，
必须显式放开监听，同时告诉网关放行浏览器来源——两处缺一不可：

```bash
# 终端 1：前端绑全网卡（默认不带 --host，这条是独立的显式命令）
pnpm run dev:lan

# 终端 2：网关放行实际来源（把 IP 换成开发机的局域网地址）
export JWT_SECRET=$(openssl rand -base64 48)     # 网关缺密钥会直接启动失败
export CAMPUS_CORS_ALLOWED_ORIGIN_PATTERNS="http://192.168.1.20:5173"
cd ../backend/api-gateway && mvn -o -DskipTests spring-boot:run -Dspring-boot.run.profiles=edge
```

然后在另一台设备打开 `http://<开发机局域网IP>:5173`。

**来源不允许写成通配**：`CAMPUS_CORS_ALLOWED_ORIGIN_PATTERNS` 是显式枚举，逗号分隔，
不允许回落成 `*`。网关同时开着 `allowCredentials`，通配等于允许任意站点借用户凭证读响应。
清单为空时的语义是「只放行本机」，不是「放行全部」。

**放开监听是已知风险**：`dev:lan` 把开发服务器绑到 `0.0.0.0`，同一网段的任意设备
都能打开这个站点，包括没有账号的设备。仅在没有不可信设备的网络里使用；用完改回
`pnpm run dev`。开发服务器没有鉴权、源码与 sourcemap 都可读，不要当成部署形态。

HMR 的 websocket 地址由客户端按浏览器当前地址回连，不写死主机名；只有在反向代理
换了外部端口时才需要传 `VITE_DEV_HMR_PORT`。

生产/容器形态走 nginx 同源反代（`Dockerfile` + `nginx.conf`，监听 `0.0.0.0:80`），
此时前端与后端同源，不涉及跨域；绑定地址由 compose 的 `WEB_BIND` 控制，
默认 `0.0.0.0:80`，改成 `127.0.0.1:80` 就只有本机可访问。

---

## 2. 目录结构

```text
frontend/
├── index.html
├── vite.config.js         # /api → :8080、/ws → :8087 代理；echarts/g6/element 分包
├── scripts/
│   ├── check-contract.mjs # 契约自检：路径比对契约、禁 v-html、ADR-09 标注、depth≤2、禁课程字样
│   └── check-scene-panel.mjs # 场景面板自检：位置源/隐私演示数据与配置对齐、无越界写入口
└── src/
    ├── main.js
    ├── App.vue            # 演示数据角标 + WS 生命周期
    ├── api/index.js       # 9 个服务 60+ 接口，路径严格对齐 API 契约
    ├── router/index.js    # 路由守卫（L1 角色 + L2 权限点，对接 ADR-06）
    ├── stores/            # user（权限/scope）、app（响应式）、notify（WS 消息/实时点）
    ├── utils/
    │   ├── request.js     # Axios 封装：token 注入 / 错误码分段 / 刷新令牌 / 演示降级
    │   ├── websocket.js   # notification-service WS：心跳 25s / PONG 60s 超时 / 指数退避重连
    │   ├── constants.js   # 错误码总表、SCOPE、预警状态机、图谱配色
    │   ├── format.js      # 金额 2 位、时间、数据截至文案
    │   └── mock.js        # 固定种子 20260101 演示数据（形状与契约出参一致）
    ├── layouts/BasicLayout.vue
    ├── components/        # EChartsBase / AsOfTag / ChartCard / GraphCanvas(G6) / AiChat / NotifyCenter
    └── views/
        ├── login/         # 登录（四角色一键）
        ├── student/       # 画像 / 知识图谱 / 智能推荐 / AI 助手
        ├── admin/         # 学生管理 / 预警中心 / 湖仓数据 / 用户权限 / 系统设置
        └── screen/        # 数据大屏
```

---

## 3. 项目负责人要求的六项落地对照

| 要求 | 实现位置 | 关键点 |
|---|---|---|
| ① Axios 统一封装 + 路由守卫 | `utils/request.js`、`router/index.js` | token 注入与 `X-Trace-Id`；错误码按 §0.5 分段提示（1xxxx 参数/2xxxx 认证/3xxxx 权限/4xxxx 业务/5xxxx 治理/6xxxx AI）；401/20002 自动 refreshToken 刷新并重放原请求，失败才登出；守卫做 L1 角色 + L2 权限点（ADR-06），无权限跳 `/403` |
| ② ECharts 数据大屏 | `views/screen/ScreenView.vue` | 学生增长趋势、各学院人数分布、热门课程排行（PageRank）、活跃度热力图（学院×年级）、KPI 四卡；1920×1080 设计稿等比缩放，手机改纵向流式 |
| ③ AntV G6 知识图谱 | `components/GraphCanvas.vue`、`views/student/GraphView.vue` | 拖拽画布 / 滚轮缩放 / 拖拽节点 / 点击节点出详情抽屉（属性 + 一跳邻居）；三种布局（力导向/辐射/同心圆）；depth 硬限 ≤2 并有 UI 与运行时双重拦截 |
| ④ WebSocket 实时折线 + 预警弹窗 | `utils/websocket.js`、`stores/notify.js`、大屏与预警中心 | 唯一入口 notification-service（ADR-18）；`msgType=WARNING` 触发红色 `ElNotification` + 大屏列表置顶闪烁；折线每 5s 滚动追加，保留 30 点 |
| ⑤ AI 对话框 | `components/AiChat.vue` | NL2SQL 问答（展示 SQL、执行耗时、模型名、可切换图表、结果表格）；画像报告**强制展示 disclaimer**；60002/60003/60001/60004 逐一给中文提示 |
| ⑥ 响应式适配 | `styles/index.css`、各页面 media query | 断点 767/1199；手机端侧栏转抽屉、大屏转单列、表格横向滚动；G6 移动端禁用 drag-node 改触控缩放 |

---

## 4. ADR 落实清单

| ADR / 确认 | 前端落点 |
|---|---|
| **ADR-06 数据范围** | `stores/user.js` 的 `scope`、`canViewStudents`；学生管理页顶部提示当前范围（ALL/COLLEGE/CLASS/SELF），真实拦截在后端 L3 |
| **ADR-09 展示口径** | `components/AsOfTag.vue` 统一「数据截至 …（T+1 批处理 / 实时）」；大屏页脚分色图例区分两类数据 |
| **ADR-05 / 18 实时预警** | `websocket.js` + `notify` store；大屏与预警中心共用同一消息流 |
| **ADR-03 模型降级** | AI 页展示主/降级模型、并发闸门、显存占用；60003 超时提示「7B 与 3B 均超过 30s」 |
| **Q-K2 NL2SQL 安全** | 对话框展示「已通过四层安全校验」标签、SQL 原文、行数上限提示；60002 明确拦截文案 |
| **Q-K 事实约束** | 画像报告 disclaimer 为必展示元素（`el-alert` warning） |
| **Q-D2 画像权重** | 系统设置页可改五项权重，校验合计=1.00 才允许保存 |
| **Q-A 性能** | 图 depth≤2、limit≤200；大屏 60s 刷新（与后端 Redis 60s 缓存一致）；AI 请求 30s 超时 |
| **Q-J 预警闭环** | 预警中心按 PENDING→FOLLOWING→CLOSED 驱动按钮显隐，40005 给出状态非法提示 |

---

## 5. 三大模块演示路径（演示脚本）

1. **登录**：`#/login` → 输入管理员账号密码 → 登录
2. **数据大屏**：`#/screen` —— 顶部 KPI、5 张图表全部标注数据截至；实时折线在动；右侧实时预警列表
3. **学生端**：`我的画像`（雷达 + 标签权重 + 推荐）→ `知识图谱`（拖拽/缩放/点节点）→ `智能推荐` → `AI 助手`（问「各学院学生人数分布」→ 出 SQL + 柱状图；切「画像报告」→ 出报告 + 免责声明）
4. **管理后台**：`学生管理`（筛选 + 画像抽屉 + AI 报告）→ `预警中心`（跟进/关闭 + 规则管理）→ `湖仓数据`（Hudi lag 与 60s SLA 参考线 + 质量报告 + 手动触发）→ `系统设置`（权重热刷）→ `用户与权限`（禁用/强制下线）
5. **降级演示**：停掉后端 → 自动进入演示模式（右下角角标）→ 全部页面仍可交互

---

## 6. 与后端的对接约定

- 所有请求经 `/api` 前缀走 api-gateway（§0.1）；开发态由 Vite 代理，生产态由 Nginx 转发。
- 响应体统一 `{code, message, data, traceId, timestamp}`，`code=0` 为成功；HTTP 状态码不承载业务语义（§3.1）。
- 分页统一 `{records,total,page,size,pages}`。
- 金额一律按字符串返回（`DECIMAL(10,2)`），前端 `format.money` 转 2 位展示。
- WebSocket 握手 `ws://host/ws/notify?token=<jwt>`；下行 `{msgType, msgId, timestamp, payload}`。
- **任何路径/字段改动必须先登记 `docs/架构设计.md` §11 契约变更记录 CC-00x**，否则 `pnpm run check` 会因路径不在契约中而失败。

---

## 7. 自检与验收

```text
$ pnpm run check
[契约自检] 扫描 33 文件，接口路径 28/28 命中契约
[契约自检] 全部通过

$ pnpm run build
✓ built in 15.17s
```

已实测（不使用系统浏览器，避免弹窗打扰）：

- `pnpm run check` → 33 文件、28/28 接口路径命中契约、0 错误
- `pnpm run build` → ✓ built，`dist/` 产物完整（echarts/g6/element 三包分离）
- `pnpm run preview` → `curl` 首页 200、主 JS 资源 200
- 页面截图需自行渲染：启动前端后在浏览器截图，或用无头浏览器批量生成（不启动系统 Edge）

---

## 8. 容器化部署（Docker，供 T5 的 compose 引用）

> 项目负责人已定：**Docker 部署在 WSL2 Ubuntu 里做**，Windows 本机不跑 compose。
> 本人（frontend）只交付镜像定义与站点配置，**compose 编排与实测由 T5 在 WSL 中执行**。

```text
frontend/
├── Dockerfile       # 两阶段：node:20-alpine 构建 → nginx:1.27-alpine 运行
├── nginx.conf       # 站点配置：/api → api-gateway:8080、/ws → notification-service:8087
├── .dockerignore    # 排除 node_modules / dist / 截图，减小构建上下文
└── scripts/check-nginx.mjs   # 纯静态校验，不需要 nginx 二进制、不启动容器
```

**构建（在 WSL2 Ubuntu 中执行）**：

```bash
# 默认走 daocloud 加速；若拉不到基础镜像，用官方源重试
docker build -t campus-talent-web:1.0 ./frontend
# docker build --build-arg REGISTRY=docker.io/library/ -t campus-talent-web:1.0 ./frontend
```

**compose 片段（T5 可直接粘进 docker-compose.yml 的 `frontend:` 服务）**：

```yaml
  frontend:
    build:
      context: ./frontend
      args:
        VITE_DATA_MODE: real        # 连真实后端时不要用 auto/mock
    image: campus-talent-web:1.0
    container_name: campus-web
    ports:
      - "8090:80"                   # 8080~8089 已被 10 个微服务占用，前端用 8090
    depends_on:
      - api-gateway
      - notification-service
    restart: unless-stopped
    networks:
      - campus-net                  # 必须与 api-gateway / notification-service 同网络
```

**关键约定**：

| 项 | 值 | 依据 |
|---|---|---|
| 上游网关 | `api-gateway:8080` | API契约 §0.1 统一前缀 `/api` |
| WebSocket 上游 | `notification-service:8087` | ADR-18 唯一 WS 持有者 |
| 上传体积 | `client_max_body_size 12m` | Q-U 单文件 ≤10MB，留 2MB 余量 |
| API 代理读超时 | 60s | Q-A NL2SQL 端到端 ≤15s + 本地 7B 首字延迟 |
| WS 长连接超时 | 900s | 契约 §7.1 客户端 25s 心跳、60s 无心跳断开 |
| 静态资源缓存 | `/assets/` 1 年 immutable，`index.html` no-store | 发版立即生效 |
| 健康检查 | `GET /healthz` → 200 | Dockerfile HEALTHCHECK 使用 |
| SPA 路由 | `try_files $uri $uri/ /index.html` | 前端用 hash 路由，兜底防 404 |

**自检（本机即可跑，无需 Docker）**：

```bash
pnpm run check:nginx  # 结构校验：花括号/分号/upstream 引用/端口/SLA 头/健康检查
pnpm run verify       # check + check:nginx + build 三合一
```

> 未执行 `docker build` 的原因：按项目负责人指令，容器验证等 WSL2 配好后由 T5 统一执行；
> 本机 Docker 虽可用，但避免与 T5 的编排工作冲突、也不在 Windows 侧起容器占用资源。
## 9. 已知边界

- 演示数据由 `src/utils/mock.js` 以固定种子 20260101 生成，**仅用于无后端演示**；`VITE_DATA_MODE` 默认即 `real`，显式设 `auto`/`mock` 才启用降级。
- 大屏设定 1920×1080 设计稿等比缩放；手机端改为纵向流式（不做横向滚动缩放）。
- 渲染验证只用 `build + preview + curl`，**禁止用系统 Edge 打开页面**（会弹出「无法读写数据目录」干扰）。
- 用户权限页的「角色权限点回显」为骨架实现，真实数据由 auth-service §1.9 返回。
