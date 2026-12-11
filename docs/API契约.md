# 个人关系智能引擎 · API 契约（Knife4j 风格）

> 契约版本：**v1.0（冻结于 2026-11-23）**
> 上游：`docs/需求模型.md`


---

## 0. 全局约定

### 0.1 基础信息

| 项 | 值 |
|---|---|
| 协议 | HTTP/1.1 + JSON（UTF-8） |
| 统一前缀 | `/api`（经 Nginx → api-gateway:8080 转发） |
| WebSocket | `ws://<host>/ws/notify?token=<jwt>`（notification-service 唯一持有，见 ADR-18） |
| 时间格式 | `yyyy-MM-dd HH:mm:ss`（Asia/Shanghai）；纯日期 `yyyy-MM-dd` |
| 金额精度 | `DECIMAL(10,2)`，JSON 中以字符串返回避免浮点误差，如 `"23.50"` |
| 字符集 | utf8mb4 |
| API 文档 | Knife4j（`/doc.html`），每服务独立，网关聚合入口 `/doc.html` |

### 0.2 统一响应体

```json
{
  "code": 0,
  "message": "success",
  "data": {},
  "traceId": "7f3c1a9e2b8d4c60",
  "timestamp": 1795438800000
}
```

| 字段 | 类型 | 说明 |
|---|---|---|
| code | int | 0=成功；非 0 见 §0.5 错误码 |
| message | string | 面向用户的简短中文提示 |
| data | object/array/null | 业务数据；失败时为 null |
| traceId | string | 链路追踪 ID（SkyWalking），前端可展示以便排查 |
| timestamp | long | 服务端毫秒时间戳 |

### 0.3 统一分页体

**请求参数**（Query）：`page`（默认 1，≥1）、`size`（默认 20，1–200）、`sort`（如 `createdAt,desc`，白名单字段）

```json
{
  "records": [],
  "total": 20000,
  "page": 1,
  "size": 20,
  "pages": 1000
}
```

### 0.4 鉴权与数据范围

**请求头**

| Header | 必填 | 说明 |
|---|---|---|
| `Authorization` | 是（匿名接口除外） | `Bearer <jwt>` |
| `X-Trace-Id` | 否 | 前端可透传，网关缺失时生成 |
| `X-Tenant-Id` | 否 | 网关从 JWT 的 `tenantId` claim 写入；缺省按 `default` 处理（见 §0.7） |
| `X-Tenant-Signature` | 否（带 `X-Tenant-Id` 时必带） | `X-Tenant-Id` 的 HMAC-SHA256 签名，防服务端口被直连时伪造租户；密钥只从环境变量读 |


**网关向下游注入**（业务服务只信任这些头，不重复解析 JWT）：`X-User-Id`、`X-User-Account`、`X-User-Student-Id`、`X-User-Roles`（逗号分隔）、`X-User-Scope`（`ALL|COLLEGE:12|CLASS:301|SELF`）、`X-Trace-Id`、`X-User-Perms`（逗号分隔）。

> `X-User-Perms`：`X-User-Roles` 只给角色，L2 权限点级校验需要权限点集合，故网关额外注入这一个头。

> `X-User-Student-Id` 是学号的唯一传递路径。网关**先删客户端同名头再注入**，与其余身份头同理：不删的话客户端自带学号就能越过「未绑定」查别的学生。账号未登记学号时**不写该头**（不是写空串），下游据此返回 40002。

**双层鉴权**

| 层 | 位置 | 粒度 | 失败返回 |
|---|---|---|---|
| L1 路径级 | api-gateway | 服务前缀 × 角色白名单 | 401/20001 未登录、403/30001 角色无权 |
| L2 权限点级 | 业务服务 | `@PreAuthorize("hasAuthority('user:profile:read')")` | 403/30001 |
| L3 数据范围 | 业务服务 `DataScopeAspect` | ALL/COLLEGE/CLASS/SELF 自动拼 SQL 条件 | 403/30002 数据范围越权 |

**网关路径白名单（存 Nacos `campus.gateway.auth-rules`，可热更新）**

| 路径前缀 | 允许角色 | 匿名 |
|---|---|---|
| `/api/auth/login`、`/api/auth/register`、`/api/auth/refresh`、`/api/auth/captcha` | — | ✅ |
| `/api/auth/logout`、`/api/auth/permissions` | 全部已登录 | ❌ |
| `/api/admin/**` | ADMIN | ❌ |
| `/api/teacher/**` | TEACHER, ADMIN | ❌ |
| `/api/counselor/**` | COUNSELOR, ADMIN | ❌ |
| `/api/**`（其余） | 全部已登录 | ❌ |
| `/ws/**` | 全部已登录（token 在 query） | ❌ |

### 0.5 错误码总表

| code | HTTP | 含义 | 典型触发 |
|---|---|---|---|
| 0 | 200 | 成功 | — |
| 10001 | 400 | 参数校验失败 | 必填缺失、格式错误、超范围 |
| 10002 | 400 | 请求体解析失败 | JSON 语法错误 |
| 10003 | 400 | 分页参数非法 | size>200、page<1 |
| 20001 | 401 | 未登录或凭证缺失 | 无 Authorization |
| 20002 | 401 | Token 过期 | exp 已过 |
| 20003 | 401 | Token 已失效 | 黑名单命中（登出/强制下线） |
| 20004 | 423 | 账号已锁定 | 连续失败 5 次（ADR-15） |
| 20005 | 403 | 账号已禁用 | status=0 |
| 20006 | 401 | 凭证错误 | 账号或密码错 |
| 30001 | 403 | 角色无权访问 | L1/L2 拦截 |
| 30002 | 403 | 数据范围越权 | L3 拦截（如辅导员查非本班学生） |
| 30003 | 403 | 内部接口令牌无效 | 内部端点只认 `X-Internal-Token`，业务 ADMIN 也会被拒 |
| 40001 | 200 | 学号/工号已存在 | 注册重复 |
| 40002 | 404 | 学生不存在 | studentId 无效 |
| 40003 | 404 | 课程不存在 | courseId 无效 |
| 40004 | 404 | 预警记录不存在 | warningId 无效 |
| 40005 | 409 | 状态流转非法 | 对已 CLOSED 预警再次跟进 |
| 40006 | 429 | 上传配额超限 | 单用户 >200MB（ADR-14） |
| 40007 | 400 | 文件类型不支持 | 不在白名单 |
| 40008 | 413 | 文件过大 | >10MB |
| 40009 | 409 | 导出任务过多 | 同用户并发导出 >2 |
| 42901 | 429 | 租户配额超限 | 场景数、图节点数或事件速率越过租户上限 |
| 50000 | 500 | 服务内部错误 | 未捕获异常，服务端日志有堆栈 |
| 50001 | 503 | 下游服务不可用 | Feign 调用失败 |
| 50002 | 429 | 触发限流 | Sentinel 流控 |
| 50003 | 503 | 熔断降级 | Sentinel 熔断打开 |
| 50004 | 504 | 调用超时 | Feign readTimeout |
| 60001 | 503 | AI 模型不可用 | Ollama 未启动 / 并发闸门满 |
| 60002 | 422 | 生成的 SQL 未通过安全校验 | ADR-10 四层校验失败 |
| 60003 | 504 | 推理超时 | 30s 超时且降级模型亦失败 |
| 60004 | 404 | 画像数据未就绪 | Spark 批处理未产出 |
| 60005 | 503 | 图数据库不可用 | Neo4j 连接失败或不可达 |

**分段的由来**：30003 与 30001 的区别是「入口不对」而不是「角色不够」——调用方可能已经登录，问题出在没走内部令牌通道，所以给 403 而不是 401。42901 落在 429 段：租户配额与限流同族，都是「这次请求本身没毛病，但当前额度用完了」。50000 与 50001 分开：前者是本服务自己抛了没接住的异常，后者是下游没响应，处置动作不同（看本服务日志 vs 看下游健康）。60005 与 60004 分开：60004 是图数据没算出来、服务是好的，60005 是图数据库连不上、算也没用。

**HTTP 列的口径**：这一列是语义参考值，前端一律按 `code` 分流。graph-service 的全局异常处理器把业务异常统一收敛成 HTTP 200 + `code`（见该服务 `GlobalExceptionHandler`），网关与其余服务按本列状态码返回。核对线上行为时以 `code` 为准。

### 0.6 幂等与并发

- **写接口幂等**：POST/PUT 支持 `Idempotency-Key` 头（可选），服务端 Redis 记录 10 分钟。
- **乐观锁**：预警跟进、画像配置等更新接口传 `version`，冲突返回 40005。
- **限流**：网关对 `/api/ai/**` 默认 5 QPS/用户；`/api/auth/login` 10 QPS/IP。

### 0.7 多租户约定

租户身份经 `X-Tenant-Id` 头注入：网关从 JWT 的 `tenantId` claim 写入，业务服务只信任网关注入的头，不透传客户端自报值。带该头的请求须同时带 `X-Tenant-Signature`（对租户 id 做 HMAC-SHA256，输出小写十六进制），签名校验不过返回 40004；头存在但租户 id 不满足字符集或超长返回 40005，**不静默回落 `default`**。不带头的请求按 `default` 处理，与单租户改造前一致（默认租户是公共演示数据，不构成越权）。签名密钥只从环境变量注入（`TenantSignature.SECRET_ENV`），不写入配置或文档示例。

**租户 id 形状**：`default` 租户的图 id 不加前缀，与改造前逐字节一致，如 `S:1`；其他租户为 `租户|原id`，如 `t2|S:1`。分隔符用竖线不用冒号——冒号已被业务 id 占用（`S:1`），再用会造成拆分歧义。前缀由 `SceneTypeRef.globalId` 统一加，DAO 与存储层不各加一遍。

**审计与告警的租户过滤**：`/api/graph/audit/**` 仍是登录即可，但**只能看自己租户**——`tenant_id` 由 `TenantContext` 注入，查询参数无法覆盖；跨租户查询要显式走内部令牌入口。轨迹告警落库带 `tenant_id` 列，按该列过滤而不是从 `subjectId` 拆前缀；`subjectId` 在带前缀后形状会变，按冒号切割会拿到错的一半。

**租户相关错误码语义**（复用全局码，不新增码值）：

| code | 租户场景含义 |
|---|---|
| 40003 | 租户配额超限（`TENANT_QUOTA_EXCEEDED`，设计口径；消息带维度与当前/上限值） |
| 40004 | 跨租户写入被拒，或 `X-Tenant-Signature` 校验不过 |
| 40005 | 租户标识非法（`TENANT_NOT_ALLOWED` / 字符集或长度不符） |

**跨租户管理入口**：`/api/graph/admin/tenants/**` 共 **4 个只读接口**，鉴权一律 `checkPlatformOnly`——只认 `X-Internal-Token`，业务 ADMIN 角色即使持有合法 token 也拒。设计 K-06「运营看板是否可跨租户」已由评审确认为**可接入**。

| 方法 | 路径 | 入参 | 返回要点 |
|---|---|---|---|
| GET | `/api/graph/admin/tenants/overview` | `tenantIds`（可重复或逗号分隔，空则只查 default） | 各租户图规模聚合：节点数、边数、算法结果条数 |
| GET | `/api/graph/admin/tenants/guards` | 无 | 全平台租户的准入名单与配额上限快照 |
| GET | `/api/graph/admin/tenants/{tenantId}/quota` | 路径参数 `tenantId` | 该租户的生效配额（**只给上限**，用量走 usage） |
| GET | `/api/graph/admin/tenants/{tenantId}/usage` | 路径参数 `tenantId`；可选 `withQuota`（默认 false） | 该租户当前用量；`withQuota=true` 时附带配额上限 |

**请求头**：`X-Internal-Token` 必填，值与 `GRAPH_INTERNAL_TOKEN` 环境变量一致。缺失或不匹配返回 30003。

**为什么 quota 与 usage 分成两个接口**：混在一起时字段名稍有歧义就会被读反——前端把用量当上限画进度条，或把上限当已用量告警。分开后各自单一职责，`withQuota` 只是可选的便利视图。

**为什么 ADMIN 角色也不能调**：ADMIN 是业务角色（管本租户的业务数据），跨租户是平台运维权限。两者混用会让「某个租户的管理员能看全平台规模」变成默认行为。

> 四个接口均已实现并有单测覆盖（`TenantOverviewTest`、`TenantQuotaIntegrationTest`、`TenantGuardServiceTest`）。
>

---

## 1. auth-service（认证授权）· :8081

权限点前缀：`auth:*`。数据表见 `docs/数据库设计.md` §2.1。

### 1.1 注册 `POST /api/auth/register`（匿名）

| 项 | 内容 |
|---|---|
| 鉴权 | 匿名 |
| 权限点 | — |

**入参（Body）**

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| account | string | ✅ | 学号/工号，6–20 位数字字母 |
| password | string | ✅ | 8–32 位，至少含字母+数字 |
| name | string | ✅ | 2–50 字 |
| roleCode | string | ✅ | 学生自助注册**只允许 STUDENT**；TEACHER/COUNSELOR/ADMIN 仅管理员创建 |
| studentId | number | 否 | 学号，**仅管理员创建学生账号时可带**；自助注册传了也按未绑定处理。一个学号只能绑一个账号 |

**出参**

```json
{ "code": 0, "message": "success", "data": { "userId": 10001, "account": "20210001" }, "traceId": "…", "timestamp": 1795438800000 }
```

**错误码**：40001 学号已存在、10001 参数非法、30001 越权注册高权限角色。

> `studentId` 显式登记后账号与学号解耦。自助注册不允许自带学号：否则任何人填别人的学号注册，SELF 数据范围就直接指向那个学生。学号只由管理员创建学生账号时登记，落在 `campus_auth.sys_user.student_id`（唯一约束）。

**说明**：注册成功后发 Kafka `campus.notice.send`（欢迎站内信），并初始化 `campus_user.student_info` 空记录（通过 Feign 或事件，默认事件）。

### 1.2 登录 `POST /api/auth/login`（匿名）

**入参**

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| account | string | ✅ | 学号/工号 |
| password | string | ✅ | 明文，服务端 BCrypt 校验 |
| deviceId | string | 否 | 客户端持久化的设备标识，8–64 位字母数字、`_`、`-`；缺省或格式非法时服务端生成并回传 |
| deviceName | string | 否 | 可读设备名，如 Windows · Chrome；缺省时由 User-Agent 推导 |
| platform | string | 否 | web / ios / android / windows / mac / linux；缺省时由 User-Agent 推导 |

**出参**

```json
{
  "code": 0, "message": "success", "traceId": "…", "timestamp": 1795438800000,
  "data": {
    "token": "eyJhbGciOiJIUzI1NiJ9…",
    "refreshToken": "eyJhbGciOiJIUzI1NiJ9…",
    "tokenType": "Bearer",
    "deviceId": "9f2c1d7e4a6b4f30",
    "deviceSessionLimit": 5,
    "singleSession": true,
    "expiresIn": 7200,
    "user": { "userId": 10001, "account": "20210001", "studentId": 20210001, "name": "张三",
              "roles": ["STUDENT"], "scope": "SELF", "avatarUrl": "…" }
  }
}
```

**错误码**：20006 账号或密码错（**统一提示，不区分账号是否存在**，防枚举）、20004 账号锁定（连续 5 次失败锁 15 分钟，ADR-15）、20005 账号禁用。
**副作用**：写 `login_log`；成功则 `DEL auth:fail:{account}`；jti 存 Redis `auth:token:{jti}`（TTL=过期时间）；登记设备会话（`auth:dev:set:{userId}`、`auth:dev:info:{userId}:{deviceId}`、`auth:dev:access:{userId}:{deviceId}`、`auth:dev:refresh:{userId}:{deviceId}` 及 jti 反查键）。
**多设备语义（两种模式，由 `campus.auth.device.single-session` 决定）**

| 模式 | 开关值 | 行为 |
|---|---|---|
| 单会话顶替（默认） | `true`（环境变量 `AUTH_DEVICE_SINGLE_SESSION`） | 新登录**顶掉该账号全部其它设备**，登录后设备列表只剩刚登录的一台。`max-sessions` 在此模式下**不生效**——顶替总是把设备数压到 1，上限值被架空 |
| 并存 | `false` | 同一账号可在多台设备并存登录，互不顶替。超过并发上限 `campus.auth.device.max-sessions`（环境变量 `AUTH_DEVICE_MAX_SESSIONS`，默认 5，0 表示不限制）时，挤下最久未活跃的那台并撤销其会话，本次登录照常成功 |

**默认顶替**（评审确认「希望默认就顶替」）：本项目面向「一人一台设备」的使用形态，并存会让用户在多台设备上都留着会话、自己也记不清在哪登录过。

**升级影响（真实行为变更）**：默认值从 `false` 改为 `true` 后，升级瞬间已登录的多台设备会在该账号**下一次登录**时被顶掉。需要并存语义的部署显式设 `AUTH_DEVICE_SINGLE_SESSION=false`。

**max-sessions 默认失效**：因为默认开启单会话，`campus.auth.device.max-sessions`（默认 5）在默认部署下**不再起作用**——顶替总把设备数压到 1，上限永远触不到。只有显式关闭单会话后它才恢复作用。运维排查「为什么上限 5 但只能登一台」时，答案是这个开关而不是上限配置。

**出参 `singleSession`** 如实反映当前生效模式。前端据此提示「在其它设备登录会顶掉这台」，而不是拿 `deviceSessionLimit == 1` 去猜——上限为 1 也可能是配置成 1 的并存模式。

**顶替走的是会话撤销，不是账号级失效**：被顶替设备的 access jti 进黑名单（网关立即拒绝）、refresh jti 删除并打撤销标记（无法续期），但**不写账号级失效标记**。否则用户重新登录会撞上自己的历史标记——这正是「踢一台变成踢整个账号」的成因。
**deviceId 校验**：只接受 8–64 位 `[A-Za-z0-9_-]`。它会被拼进 Redis 键，冒号会让不同设备的记录串味，不合规的值一律重新生成。

### 1.3 刷新 Token `POST /api/auth/refresh`（匿名，需 refreshToken）

入参 `{ "refreshToken": "…" }`；出参同登录（新 token + 新 refreshToken，refreshToken 一次性轮换）。
**错误码**：20002 过期、20003 已失效。三种失效路径必须区分：

| 情形 | 行为 |
|---|---|
| 该设备已被 §1.11 撤销，**或被 §1.2 单会话顶替** | 返回 20003，**不**整账号下线（否则踢一台会连带同账号其它设备） |
| 令牌不属于任何登记设备（本次上线前签发的旧令牌） | 返回 20003，不牵连账号 |
| 令牌确属在用设备但已被消费过 | 判定重放，整账号下线 |

**单会话顶替为什么必须落到第一行**：被顶替设备的旧 refresh 若落进第三行（重放判定），会 `kickAll` 把刚登录的新设备一起踢掉——用户表现为「换台设备登录后两台都登不上」。实现上靠撤销标记（`auth:dev:revoked:{jti}`）把两者分开：顶替时写标记，重放判定前先查标记。

**副作用**：刷新成功后设备记录里的 access/refresh jti 换成新签发的这一对，并更新 `lastActiveAt`；否则撤销该设备时拉黑的是已过期的旧 jti，撤销形同无效。

### 1.4 登出 `POST /api/auth/logout`

鉴权：已登录。入参：无（从 Header 取 jti）。
**副作用**：把当前 jti 写入 `auth:blacklist:{jti}`，TTL 至 token 自然过期。
**出参**：`{"code":0}`。错误码：20001。

### 1.5 查询本人权限 `GET /api/auth/permissions`

鉴权：已登录。出参：

```json
{ "code": 0, "data": {
  "userId": 10001, "roles": ["STUDENT"], "scope": "SELF",
  "permissions": ["user:profile:read", "user:portrait:self", "ai:nl2sql:use", "graph:recommend:read"],
  "menus": [{ "code": "screen", "name": "数据大屏", "allowed": false }]
}}
```

**说明**：前端路由守卫与菜单渲染依赖此接口（ADR-06）；`menus` 为角色可见菜单清单。

### 1.6 管理员 · 用户分页 `GET /api/admin/users`

鉴权：ADMIN。权限点 `auth:user:list`。
Query：`page`、`size`、`keyword`（账号/姓名模糊）、`roleCode`、`status`、`deptId`。
出参 records 项：`{ userId, account, studentId, name, roleCode, scopeType, scopeValue, status, lastLoginAt, createdAt }`。

> 未绑定学号的账号该字段为 `null`，前端据此显示「未绑定」，不拿 account 当学号。

### 1.7 管理员 · 禁用/启用 `PUT /api/admin/users/{userId}/status`

入参 `{ "status": 0 }`（0 禁用 / 1 启用）。
**副作用**：禁用时遍历该用户 jti 写黑名单（强制下线）。
错误码：40002 用户不存在、30002 越权。

### 1.8 管理员 · 强制下线 `POST /api/admin/users/{userId}/force-logout`

出参 `{ "code": 0, "data": { "kickedSessions": 2 } }`。错误码：40002。

### 1.10 本人设备列表 `GET /api/auth/devices`（已登录）

只返回本人设备；管理员查看他人设备不在本接口范围内。

```json
{ "code": 0, "data": {
  "items": [
    { "deviceId": "9f2c1d7e4a6b4f30", "deviceName": "Windows · Chrome", "platform": "windows",
      "firstLoginAt": 1795438800000, "lastActiveAt": 1795439100000,
      "lastIp": "192.168.1.20", "userAgent": "Mozilla/5.0 …" }
  ],
  "total": 1,
  "maxSessions": 5,
  "singleSession": true
}}
```

单会话模式下 `total` 恒为 1（登录时已顶掉其它设备）；`maxSessions` 仍回传配置值但在该模式下不生效，`singleSession` 是判断当前语义的依据。

按 `lastActiveAt` 倒序。时间为 epoch 毫秒，由前端按本地时区渲染。Redis 不可用时 `items` 为空列表并告警，不返回 5xx。

### 1.11 按设备撤销 `DELETE /api/auth/devices/{deviceId}`（已登录）

出参 `{ "code": 0, "data": { "deviceId": "…", "revoked": true } }`。
**副作用**：该设备的 access jti 进黑名单（网关立即拒绝）、refresh jti 删除并打撤销标记（无法续期），设备记录与归属键一并清理。
`revoked=false` 表示账号下没有这台设备（已撤销/已过期/非本人设备）——撤销的目标状态已成立，不返回 4xx。
允许撤销当前正在使用的设备，等价于在该设备上退出登录。错误码：10001 deviceId 为空、50001 缓存服务不可用。

### 1.9 管理员 · 角色权限配置 `PUT /api/admin/roles/{roleCode}/permissions`

入参 `{ "permissionCodes": ["user:profile:read", "…"], "version": 3 }`。
错误码：40005 版本冲突、10001 权限点不存在。
**副作用**：更新 `sys_role_permission`，刷新 Redis 权限缓存 `auth:perm:{roleCode}`。

---

## 2. user-service（用户与画像）· :8082

权限点前缀：`user:*`。**数据范围 L3 强制生效**（辅导员仅本班、教师仅所授课程相关学生、管理员全校）。

### 2.1 本人资料 `GET /api/users/me`

鉴权：已登录。出参：

```json
{ "code": 0, "data": {
  "studentId": 20210001, "name": "张三", "gender": 1,
  "deptName": "计算机学院", "majorName": "软件工程", "grade": 2021,
  "className": "软工2101", "phone": "138****0000", "email": "z***@edu.cn",
  "avatarUrl": "https://…/avatar/20210001.jpg", "signature": "好好学习"
}}
```

**说明**：手机号/邮箱按当前用户可见性脱敏返回（本人返回全量，他人返回脱敏）。

### 2.2 更新本人资料 `PUT /api/users/me`

入参（均可选，至少一项）：`{ "nickname": "", "signature": "", "avatarFileId": 123, "phone": "", "email": "" }`。
**校验**：signature ≤200 字且经 `POST /api/ai/moderate` 敏感词检查（静态敏感词 + 人工复核），命中返回 40005 + 具体命中词。
错误码：10001、40005、40007。

### 2.3 查询画像 `GET /api/users/{studentId}/portrait`

鉴权：已登录 + 数据范围校验（学生只能查自己 → 越权 30002）。

**出参**

```json
{ "code": 0, "data": {
  "studentId": 20210001, "name": "张三", "deptName": "计算机学院", "className": "软工2101",
  "activityLevel": "HIGH", "potentialScore": 78.40,
  "components": { "score": 82.0, "borrow": 66.7, "courseBreadth": 50.0, "club": 80.0, "honor": 60.0 },
  "interestTags": ["计算机/编程", "科幻小说", "科技创新"],
  "communityLabel": "考研党",
  "metrics": { "gpa": 3.42, "failCourseCount": 1, "consumeAvg30d": "23.50", "borrowCount90d": 8 },
  "dataAsOf": "2026-11-23 02:15:00",
  "algoVersion": "v1"
}}
```

**错误码**：30002 越权、60004 画像未就绪（Spark 未产出）。
**说明**：`dataAsOf` 是 ADR-09 的强制字段，前端必须展示「数据截至」。

### 2.4 画像标签列表 `GET /api/users/{studentId}/tags`

出参：`{ "code": 0, "data": [ { "tagCode": "BOOKWORM", "tagName": "书虫型", "weight": 0.8231 } ] }`（按 weight 降序）。

### 2.5 可能认识的人 `GET /api/users/me/classmates`

Query：`limit`（默认 10，≤50）。**实现**：Feign → graph-service `/api/graph/recommend/classmates`（ADR-07 读多服务允许）。
出参：`{ "code":0, "data": [ { "studentId": 20210002, "name": "李四", "reason": "同寝室/同社团/共同课程3门", "similarity": 0.82 } ] }`。

### 2.6 行为埋点上报 `POST /api/users/behavior`

入参：`{ "action": "VIEW_PORTRAIT", "targetType": "STUDENT", "targetId": "20210001" }`。
**异步**：立即返回 `{"code":0}`，后台发 Kafka `campus.behavior.log`（至多一次，允许丢）。
错误码：10001。

### 2.7 学生分页查询（教师/辅导员/管理员）`GET /api/users/students`

鉴权：TEACHER / COUNSELOR / ADMIN + 权限点 `user:student:list`。
Query：`page`、`size`、`keyword`、`deptId`、`classId`、`grade`、`activityLevel`、`minPotential`、`maxPotential`。
**数据范围**：COUNSELOR 强制 `class_id = X-User-Scope`；TEACHER 强制限定「所授课程的学生集合」（通过 `campus_data.ods_score` 的 teacher_course 关系子查询）；ADMIN 全量。
出参 records：`{ studentId, name, deptName, className, activityLevel, potentialScore, failCourseCount, dataAsOf }`。

### 2.8 预警跟进记录 `POST /api/users/warnings/{warningId}/follow`

鉴权：COUNSELOR / ADMIN，权限点 `user:warning:follow`。
Query：`studentId` **必填**（`long`）。L3 数据范围校验需要学生维度，只给路径参数 `{warningId}` 取不到（`UserController#follow` 的 `@RequestParam long studentId`）。
入参 `{ "remark": "已联系家长，安排学业辅导", "nextFollowAt": "2026-11-30 10:00:00" }`。
出参 `{ "code": 0, "data": { "followUpId": 501 } }`。错误码：40004 预警不存在、30002 越权、40005 已关闭。

### 2.8.1 学生档案批量写入与计数（运维）`POST /api/users/students/archive`、`GET /api/users/students/archive/count`

鉴权：`user:student:list`（管理员/教师/辅导员）。学生账号没有该权限，调用返回 30001。

**为什么需要**：图里灌了 120 个学生节点，档案表只有 2 条演示账号，大屏的「学生总数」取档案表（权威口径：谁真的在册），于是显示 2 而图里 120。两个数都是真的，差别在「有没有建档」——没有同步手段时这个差异会被读成「大屏算错了」。

写入入参是一个数组，每项：

```json
[ { "studentId": 20210001, "name": "学生1", "deptName": "院系1", "className": "班级2001", "grade": 2021, "deptId": 1, "classId": 2001 } ]
```

`studentId` 与 `name` 之外都可缺省。出参：

```json
{ "code": 0, "data": { "submitted": 120, "written": 120, "total": 120 } }
```

**幂等**：按 `studentId` upsert。已存在的档案只更新姓名与院系班级，`createdAt` 保持原值——重置建档时间会让这个字段失去意义。重复调用不会产生重复档案，`total` 不变。

**不删除**：只做写入。档案是权威数据，误删比少一条严重得多。

计数接口返回 `{ "total": N }`，供运维核对档案与图是否同步。

### 2.9 画像算法权重查询/更新（管理员）`GET|PUT /api/admin/portrait/weights`

**权重放 Nacos 配置可动态刷新。**
`GET` 出参：

```json
{ "code": 0, "data": {
  "source": "nacos",
  "configKey": "campus.portrait.weights",
  "version": "v1",
  "potential": { "score": 0.40, "borrow": 0.20, "courseBreadth": 0.20, "club": 0.10, "honor": 0.10 },
  "activity": { "login": 0.30, "consume": 0.25, "borrow": 0.25, "libGate": 0.20 },
  "thresholds": { "veryHigh": 0.8, "high": 0.6, "medium": 0.4, "low": 0.2 },
  "appliedAt": "2026-11-23 02:00:00"
}}
```

`PUT` 入参同结构（`potential` 五项之和必须 = 1.00，否则 10001）；**改后无需重启**，Nacos `@RefreshScope` 生效，下次 Spark 批处理使用新权重。
---

## 3. data-service（数据与湖仓）· :8083

权限点前缀：`data:*`。

### 3.1 数据概览 `GET /api/data/overview`（ADMIN/TEACHER）

出参：

```json
{ "code": 0, "data": {
  "studentTotal": 20000, "courseTotal": 3000, "teacherTotal": 800, "clubTotal": 300,
  "odsRowCounts": { "ods_consume": 1200000, "ods_borrow": 1000000, "ods_score": 1500000, "ods_lib_gate": 900000 },
  "hudiTables": [ { "table": "ods_consume", "rows": 1200000, "lastCommit": "2026-11-23 21:05:12", "lagSeconds": 38 } ],
  "dataAsOf": "2026-11-23 21:05:12"
}}
```

**说明**：`lagSeconds` = 现在 − 最近一次 Hudi commit 时间，用于验证 **CDC 入湖 P95≤60s** 的性能目标。

### 3.2 湖仓作业列表 `GET /api/data/jobs`

Query：`page`、`size`、`jobType`（SPARK|FLINK）、`status`（RUNNING|SUCCESS|FAILED）。
出参 records：`{ jobId, jobName, jobType, status, startAt, endAt, durationMs, inputRows, outputRows, error }`。

### 3.3 手动触发作业 `POST /api/data/jobs/{jobName}/trigger`

鉴权：ADMIN，权限点 `data:job:trigger`。
入参：`{ "bizDate": "2026-11-22" }`（可选，补跑指定日期）。
出参：`{ "code": 0, "data": { "jobId": "portrait-batch-20261122", "accepted": true } }`。
**说明**：异步执行立即返回；进度查 3.2。错误码：40005（同名作业正在运行）、30001。

### 3.4 数据质量报告 `GET /api/data/quality/{bizDate}`

出参：

```json
{ "code": 0, "data": {
  "bizDate": "2026-11-22", "passCount": 8, "failCount": 0,
  "checks": [
    { "code": "DQ-01", "name": "学生总数=20000", "passed": true, "actual": 20000 },
    { "code": "DQ-04", "name": "成绩区间[0,100]", "passed": true, "actual": "min=0,max=100" }
  ]
}}
```

### 3.5 数据字典 `GET /api/data/dict/tables`

出参：`{ "code":0, "data": [ { "schema":"campus_user", "table":"student_portrait", "comment":"画像宽表", "columns":[ {"name":"student_id","type":"BIGINT","comment":"学号"} ] } ] }`。
**用途**：ai-service 的 NL2SQL 提示词注入（**只返回白名单视图，不含 auth 库敏感表**）。

---

## 4. graph-service（图计算与推荐）· :8084

权限点前缀：`graph:*`。**本服务是 Neo4j 唯一写入者**。

### 4.1 图谱数据 `GET /api/graph/graph`

Query：`centerType`（节点类型标签，取值随当前场景变化：campus 为 Student/Course/Teacher/Club/Dorm/Dept/Major，配置驱动场景为配置里声明的 `graphLabel`）、`centerId`、`depth`（1–2，默认 1）、`limit`（默认 200，≤500）、`asOf`（可选，ISO-8601 带时区偏移）。

`centerType` 不做固定清单校验：合法值由当前场景的类型目录决定，查不到返回 40001，消息里带当前场景可选清单。换场景不需要改代码，也不需要改这份契约。

**`asOf` 语义**：只保留 `validFrom <= asOf` 且（`validTo` 为空或 `validTo > asOf`）的边，回答「那天这张图长什么样」。`stats.asOfApplied` 为 `false` 表示当前存储不支持时间窗、退回当前视图——**前端必须照实提示，不能把未过滤的结果当历史**。

`asOf` 与 `depth`/`limit` 同属 `GraphQueryRequest`，Controller 无独立参数；格式非法返回 40001，消息里带示例格式。带 `asOf` 时节点属性按 `<key>ObservedAt` 裁剪，`avg` 的 `_sum`/`_n` 在返回前还原成均值，辅助属性不外露。

出参：

```json
{ "code": 0, "data": {
  "nodes": [ { "id": "S:20210001", "label": "Student", "name": "张三", "props": { "deptName": "计算机学院", "pagerank": 0.0021 } } ],
  "edges": [ { "id": "E:1", "source": "S:20210001", "target": "C:1001", "type": "TAKES", "props": { "score": 88.5 } } ],
  "stats": { "nodeCount": 42, "edgeCount": 67, "truncated": false }
}}
```

**错误码**：10001（depth>2 拒绝，防图爆炸）、30002 越权。
**性能**：图 2 跳查询要求 ≤1s；实现必须限制 depth≤2 且 limit≤500。

### 4.1.1 按类型列节点 `GET /api/graph/nodes`

Query：`nodeType`（可选，图标签；不传表示全部类型）、`page`（默认 1）、`size`（默认 500，≤500）。

与 §4.20 的 `GET /api/graph/admin/node-catalog` 是同一份数据，区别在鉴权通道：那一条要内部令牌（`X-Internal-Token`），只给运维与 ai-service 回填向量用；这一条走 JWT，浏览器可以直接调。

**为什么需要它**：页面要回答「图里一共有多少个项目/医生」这类问题。只按一个中心点取两跳子图，连通性不保证覆盖全部节点——实测企业场景 3 个项目彼此没有共享成员时，从第一个项目取两跳只拿到 2 个，汇总写成「2 个项目 · 8 名员工」，而图里是 3 个项目。企业项目协作网络页与医院排班冲突检测页都靠这条接口取全量。

出参：

```json
{ "code": 0, "data": {
  "page": 1, "size": 500, "total": 8, "totalPages": 1,
  "items": [ { "globalId": "E:1001", "nodeType": "Employee", "props": { "employeeId": "1001", "name": "陈立" } } ],
  "snapshotTruncated": false
}}
```

`total` 是权威值，`items` 是当页；`snapshotTruncated` 为 true 表示图快照在取数时被截断，此时 `total` 只反映快照内的数量。

**错误码**：30002 越权。

### 4.2 学生图标签 `GET /api/graph/student/{studentId}/tags`

出参：`{ "code":0, "data": { "communityLabel": "考研党", "communityId": 12, "influence": 0.73, "connectivity": { "courseCount": 18, "clubCount": 2, "crossDeptCourses": 3 } } }`。

### 4.3 课程影响力榜 `GET /api/graph/rank/courses`

Query：`top`（默认 20，≤100）、`deptId`（可选）。
出参：`{ "code":0, "data": [ { "rank":1, "courseId":1001, "courseName":"高等数学", "pagerank":0.0182, "studentCount":1203 } ] }`。
**数据来源**：`campus_graph.algo_result` 中 `algoType='PAGERANK'`（Spark GraphX 产物）。

### 4.4 社群分布 `GET /api/graph/communities`

出参：`{ "code":0, "data": [ { "label":"考研党", "studentCount":4210, "avgPotential":76.2, "topDepts":["计算机学院","数学学院"] } ] }`。

### 4.5 图推荐 · 课程 `GET /api/graph/recommend/courses`

Query：`studentId`（可空，空则取当前用户）、`top`（默认 10，≤50）。
出参：`{ "code":0, "data": [ { "courseId":1008, "courseName":"机器学习", "score":0.87, "reason":"12 位和你同为考研党的同学选了这门课" } ] }`。
**算法**：见 `docs/架构设计.md` §6.3（相似同学 50 人 → 已选未选差集 → PageRank 加权）。
错误码：40002、60004（图数据未就绪）。

### 4.6 图推荐 · 社团 `GET /api/graph/recommend/clubs` — 参数同上，出参结构同 4.5。

### 4.7 图同步接口（内部，非前端）`POST /api/graph/sync`

鉴权：内部服务调用（`X-Internal-Token` 校验，网关阻断外部访问）。
入参：`{ "op":"UPSERT|DELETE", "nodeType":"Student", "nodeId":"20210001", "props":{}, "edges":[{"type":"TAKES","to":"C:1001","props":{}}] }`。
出参：`{ "code":0, "data": { "written": 3 } }`。
**说明**：**外部写入统一走 Kafka `campus.graph.sync`（ADR-07）**，此 HTTP 接口仅供运维手动补数。

### 4.8 场景配置 `GET /api/graph/scene/current`、`GET /api/graph/scene/list`、`GET /api/graph/scene/model`

`model` 返回场景模型的完整定义（实体类型、关系、事件、指标、规则、权重）
与 `current` 的区别是后者只给摘要计数。口径按"人看"设计，与九服务消费的
`/scene/current` 分成两个接口，各自演进——任何一方加字段都不会牵动另一方。

鉴权：登录即可。内容全是配置元数据（权重、规则名、术语），不含业务数据。
配置不可用时回落硬编码并标 `degraded=true`，不返回错误。

出参 current：`{ "code":0, "data": { "source":"config", "sceneId":"campus", "name":"校园关系", "version":"1.0.0", "status":"active", "tenantId":"default", "abilities":["dispatch","errand"], "composedFrom":["service-dispatch","service-errand"], "entityTypes":[{"key":"student","label":"学生","graphLabel":"Student"}], "entityCount":6, "relationCount":7, "eventCount":5, "metricCount":6, "ruleCount":4, "viewCount":5, "weightSum":3.0, "file":"scenes/campus.json", "privacy": { "piiAttributes":["phone"], "mask":"partial", "crossSceneSharing":false } } }`。

出参 list：`{ "code":0, "data": { "scenes":["campus","enterprise","hospital"], "allSceneIds":["campus","enterprise","hospital","location-service","service-dispatch","service-errand"], "tenantId":"default", "defaultScene":"campus", "positionSourceKind":"amap", "positionSourceKeyEnv":"AMAP_KEY", "source":"config" } }`。

**字段口径**：`scenes` 只含 `status=active` 的业务域（切换下拉框取值）；`allSceneIds` 含 draft 能力包，仅供运维核对配置全貌，前端不得拿它生成场景切换项。接单/跑腿/位置是校园通过 `compose` 叠加的能力，不是独立场景。

**字段口径**：
- `positionSourceKind` 是运行期位置源类型（`simulate` 模拟 / `amap` 高德 / `custom` 客户网关），由 `config/engine/runtime.json` 决定。旧名 `mock` 仍被接受，但加载期会归一并告警——接口只回 `simulate`，前端不要拿 `mock` 做等值判断。
- `positionSourceKeyEnv` **只回环境变量名，永不回密钥值**。前端只能展示「是否已配置密钥」的提示，不能自己读环境变量。
- `privacy` 是当前场景的隐私口径：`piiAttributes` 为登记在册的 PII 属性名、`mask` 为脱敏方式、`crossSceneSharing` 为跨场景共享开关（默认 false，前端只读）。`mask` 取值与 `scene.schema.json` 的 `privacy.mask` 枚举一致：`mask` 部分遮盖 / `hash` 哈希 / `aggregate` 仅聚合 / `none` 不处理；配置未写时默认 `none`。

**`abilities` 口径**：取值 `errand` / `dispatch` / `location`，由**叠加后的模型**判定，不是按 `sceneId` 判：`errand` 要求 `ERRAND_PUBLISHED` 与 `ERRAND_ACCEPTED` 同时存在；`dispatch` 要求 `TASK_PUBLISHED` 与 `TASK_ACCEPTED` 同时存在；`location` 要求实体 `device` 或事件 `POSITION_REPORT` 存在。因此 campus 在 compose 之后同时具备 `dispatch` 与 `errand`——按场景 id 判能力必然误判，只能用这份清单。

**`composedFrom` 口径**：本场景 `compose.include` 的原始清单，空数组表示不依赖其他包。

**`weightSum` 口径**：全场景指标权重之和。叠加后它**不是 1**（campus 叠加后是 3.0），因为每个场景包各自带一套和为 1 的评分口径。判「权重是否自洽」要按 `metrics[].group` 分组求和，不能拿这个字段当校验依据。

**`file` 口径**：相对引擎配置根的路径（如 `scenes/campus.json`），不回绝对路径；配置指到引擎根之外时原样返回，此时调用方应视为异常配置。

**降级出参**：配置目录缺失或场景未初始化时仍返回同一组字段，但 `source="enums"`、`degraded=true`、`degradeReason` 给出原因，`entityTypes` 取 `NodeType` 枚举基线，`abilities` 与 `composedFrom` 为空数组，各类计数为 0。前端据此区分「配置没读到」与「这个场景没有实体」。

### 4.9 场景热切换 `POST /api/graph/scene/switch`、`POST /api/graph/scene/rollback`

鉴权：内部令牌 `X-Internal-Token`，**不对前端开放**——切场景会改变整个服务的类型解释口径，不属于普通业务操作。无令牌返回 30003。

**switch / rollback 出参与口径**：`switch` 取 `sceneId`（必填）、`operator`、`reason`；`rollback` 只取 `operator`、`reason`，它只回退到 `previous`，不接受 `sceneId`，没有上一版本时返回 40001。

出参（两个接口同形状）：`{ "code":0, "data": { "action":"switch", "sceneId":"service-dispatch", "version":"1.0.0", "tenantId":"default", "idempotent":false, "purgedLabels":["Student","Course","Worker"], "purged":true } }`。

- `action` 取 `switch` / `noop` / `rollback`。`noop` 表示目标配置与当前生效版本的**字节指纹**相同，按幂等跳过：不改引用、不记审计、不动 previous。`idempotent` 只在 `switch` 出参里出现。
- **跨场景切换与跨场景回滚都会清图**，清理集合是「前后两个场景的 `graphLabel` 并集」。`purgedLabels` 如实回被清的标签，`purged` 是它的布尔简化，调用方据此决定要不要重新灌图。切换清、回滚不清会让回滚后的图库留下一批当前场景没有类型定义的孤儿节点。
- 同场景换版本（含同场景回滚）**不清图**，但切换仍走严格校验：实体 `key`/`graphLabel`/`idPrefix` 与关系 `key` 的变更一律拒绝，要求走「新增类型 + 离线迁移」。
- 失败不改变线上状态，返回 40001 并带校验问题清单。

### 4.9.1 场景配置校验 `GET /api/graph/scene/verify`

鉴权同 §4.9（内部令牌）。Query：`sceneId`（必填）。只校验不生效，回答「这份配置现在能不能切」。

出参：`{ "code":0, "data": { "tenantId":"default", "sceneId":"service-dispatch", "passed":true, "configDigest":"9f2c…", "issues":[] } }`。校验失败仍是 200 + `passed=false`，`issues` 逐条给出问题、`configDigest` 为 null——「配置有问题」是这次查询的答案，不是查询本身的失败。它不写切换审计。

### 4.9.2 切换审计 `GET /api/graph/scene/audit`

鉴权：登录即可（只读）。出参是数组，每项 `{ "at":"2026-12-06T13:00:00Z", "action":"initialize|switch|rollback", "fromSceneId":null, "fromVersion":null, "toSceneId":"campus", "toVersion":"1.0.0", "reason":"启动初始化" }`。启动初始化也记一条，`fromSceneId`/`fromVersion` 为 null；幂等跳过不入审计。内存环形缓冲最多 200 条，重启后清空。

### 4.10 供需双边匹配 `GET /api/graph/recommend/match`

别名 `GET /api/graph/match/bilateral` 指向同一实现，供早期接入方使用；新增调用一律用主路径。

Query：`taskId`（必填）、`top`（默认 10，≤50）、`onlyOpen`（默认 true）。
出参：`{ "code":0, "data": { "taskId":"TK:9001", "taskName":"周末搬家", "scorer":"equal-weight", "asOf":"2026-11-25 02:15:00", "items": [ { "workerId":"WK:3001", "workerName":"李四", "finalScore":0.82, "demandSideScore":0.91, "supplySideScore":0.82, "reasons": ["技能匹配 3/3", "距任务 1.2km"] } ] } }`。

**`onlyOpen` 语义**：为 `true`（默认）时只推荐还开放接单的任务（`task.status = published`）；任务已 `accepted`/`completed`/`cancelled` 时返回 40001 且消息带当前状态。传 `false` 不按状态过滤，留给对账排查。没有 `status` 属性的存量任务按"未纳入状态机"处理，不拦——缺数据不等于被否定。

> 示例中的 `TK:` / `WK:` 是 service-dispatch 场景的节点 id 前缀（取自场景配置 `idPrefix`），与 `/api/graph/graph` 返回的节点 id 同源；换场景时前缀随该场景配置变化，前端不要把前缀写死。

**评分口径**：`finalScore = min(demandSideScore, supplySideScore)`，取最小值不是加权和——一侧极低分被另一侧高分掩盖会推出对方明显不愿接的单。两侧分数都归一化到 0–1，`reasons` 给出可读的构成依据，前端逐条展示，不只给总分。
**错误码**：40002（任务不存在）、60004（图数据未就绪）。

### 4.11 存量属性观测时间迁移（内部）`POST /api/graph/admin/backfill-observed-at`

鉴权：内部令牌 `X-Internal-Token`，**不对前端开放**。给不带 `<key>ObservedAt` 的存量节点属性补基准观测时间 `2026-01-01T00:00:00+08:00`：只补标记不改值，已有标记不覆盖，`avg` 只补逻辑属性那一个标记。接口幂等，重复执行不产生额外写入，出参回本次补标记的属性条数。无令牌返回 30003。

### 4.12 审计查询（只读）

```
GET /api/graph/audit/summary?sceneId=&from=&to=
GET /api/graph/audit/events?sceneId=&from=&to=&eventType=&status=&page=1&size=50
GET /api/graph/audit/sync?sceneId=&from=&to=&op=&success=&page=1&size=50
GET /api/graph/audit/duplicates?sceneId=&from=&to=
```

鉴权：登录即可，不挂内部令牌；响应只有事件类型、状态、哈希键和截断后的错误串，不含事件体或业务明文。

`summary` 出参：

```json
{ "code":0, "data": {
  "sceneId":"service-dispatch", "from":"2026-11-20T00:00:00+08:00", "to":"2026-11-25T23:59:59+08:00",
  "events": { "applied":412, "failed":3, "pending":1, "stuck":0, "duplicates":87 },
  "sync": { "success":406, "failure":9 },
  "successRate": 0.9783,
  "byEventType": [ { "eventType":"TASK_ACCEPTED", "total":120, "failed":2 } ],
  "dupByEventType": [ { "eventType":"TASK_ACCEPTED", "count":60 } ]
}}
```

分类判定：`applied`=`status=APPLIED`；`pending`=`status=PENDING` 且 `updated_at` 在 5 分钟内；`stuck`=`status=PENDING` 且 `updated_at` 超过 5 分钟（阈值取 `EventLogDao.PENDING_TIMEOUT_MINUTES`）；`failed`=`status=FAILED`；`duplicates` 来自分钟桶计数表 `event_dup_count`，不参与幂等判定。`sync` 两组计数来自 `graph_sync_log.success`。

`events` / `sync` 分页出参统一形状：

```json
{ "code":0, "data": { "page":1, "size":50, "total":415, "items":[ … ] } }
```

- `total` 与 `items` 必须取同一快照，不做两次查询拼接。
- `size` 默认 50、上限 200；`page` 从 1 起。`size` 超上限自动收敛到 200，返回里带 `sizeClamped: true`。
- `detail` 截断到 200 字符返回（库里是 512）；`eventKey` 是哈希，可对外返回。
- `graph_sync_log` 已补 `scene_id` 列。存量行按"图标签 → 场景"映射回填：场景配置加载期强制跨场景标签不撞车，因此该映射是唯一确定的**精确值**，不是推断值。因此**不再返回 `sceneInferred`**，面板可直接按精确场景展示与筛选。
- FAILED 事件经 `POST /api/graph/admin/replay` 的 `resetFailed` 动作可回到 PENDING（K-01 确认），该状态变更同样体现在 `event_log.status`/`updated_at` 上，`events` 接口可直接观察到。
- **不返回事件体**：`event_log` 表里没有，也不准备有。

错误码：10001（窗口非法）、30002（数据范围越权）。

### 4.13 事件回放（内部）`POST /api/graph/admin/replay`

鉴权：内部令牌 `X-Internal-Token`，含 `dry-run` 在内一律校验——预演要读全窗口的事件日志，且与 `apply` 只差一个参数，按路径分权比按参数分权安全。无令牌返回 30003。

入参（Body）：

| 字段 | 必填 | 约束 |
|---|---|---|
| `sceneId` | 是 | 必须已在 `GraphTypeCatalog` 注册，否则 40001 并列出可选场景 |
| `from` / `to` | 是 | ISO-8601 带偏移，沿用 `GraphAsOfFilter.parse` 口径；`to` 晚于 `from`，窗口上限 31 天 |
| `eventTypes` | 否 | 空表示全部；类型须在场景内已声明 |
| `statuses` | 否 | 默认 `["FAILED"]`，允许 `PENDING`；`APPLIED` 允许但结果必然是 skipped |
| `mode` | 是 | `dry-run` 只算不写；`apply` 真正执行 |
| `limit` | 否 | 默认 200，上限 1000 |
| `bindPositionSource` | 否 | 默认 `false`。为 `true` 时重放**前**校验位置源可用性，不可用直接 40001 拒绝且不执行重放 |
| `bindAlertStore` | 否 | 默认 `false`。为 `true` 时重放后把本次涉及的主体写入告警 pending 队列 |
| `recomputeAfter` | 否 | 默认 `false`。为 `true` 时重放后同步触发一次该时间窗的轨迹重算 |

出参：

```json
{ "code":0, "data": {
  "mode":"dry-run", "sceneId":"service-dispatch",
  "window": { "from":"2026-11-20T00:00:00+08:00", "to":"2026-11-25T23:59:59+08:00" },
  "scanned":37, "wouldReplay":4, "skipped":33,
  "items": [
    { "eventKey":"9f2c…", "eventType":"TASK_ACCEPTED", "status":"FAILED",
      "occurredAt":"2026-11-22T10:15:00+08:00", "decision":"would-replay", "reason":null },
    { "eventKey":"3ab1…", "eventType":"TASK_COMPLETED", "status":"FAILED",
      "occurredAt":"2026-11-22T11:02:00+08:00", "decision":"skipped", "reason":"上游无事件体" }
  ]
}}
```

口径：`decision` 固定四值 `would-replay` / `replayed` / `skipped` / `failed`；`reason` 只在 `skipped`/`failed` 出现，取固定枚举 `已应用不可重放` / `上游无事件体` / `窗口外` / `场景不一致`。`dry-run` 与 `apply` 共用同一判定路径，区别只在最后一步是否执行。单条失败不中断整批，汇总里记 `failed` 继续。每次调用（含 `dry-run`）写一条 `audit_operation` 运维审计，回放本身不产生 `event_log` 新行。

**会不会二次写图**：`dry-run` 不会；`apply` 重放 `APPLIED` 或 `PENDING`（未超时）不会；`apply` 重放超过 5 分钟的卡死 `PENDING` **会**，与进程崩溃后的自动恢复同一条路径；`apply` 重放 `FAILED` 不会——`reclaimStale` 只认 `PENDING`。因此本接口的语义是「重投演练 + 失败清单导出」，不是「一键修复 FAILED」；`FAILED` 的判定会带 `needReset: true`，指向下面的 `reset-failed`。

**`apply` 需要上游事件体**：`event_log` 不含事件体，取不到原始载荷时该条如实标 `skipped` + `上游无事件体`，**不写图**。接入上游载荷通道（按 `event_key` 回查 Kafka 保留期或上游库）后才可能真正重投。

##### 三个联动参数

三个参数**默认全部 false**：回放的既有语义是「重投事件」，加联动是扩大语义。默认开会让既有调用方的行为静默变化——调用方一行没改，写图之后却多了一次告警入队与一次重算，而响应看起来仍然正常。全 false 时响应体**不含 `linkage` 字段**，与改造前逐字节一致。

| 参数 | 为 true 时的行为 | 失败/未接入时的表现 |
|---|---|---|
| `bindPositionSource` | 重放**前**调位置源 `available()`，不可用则 40001 拒绝，不执行任何重放 | 拒绝时错误码 40001，消息含具体源类型；**不做事后补**——事后补意味着图已写了一半，两份数据的先后关系无法解释 |
| `bindAlertStore` | 重放后按事件类型前缀归一到主体类型（`TASK_`→TASK、`COURIER_`/`RIDER_`→COURIER、`STUDENT_`→STUDENT），以 `event_key` 为主体 id 入队，按 `(type,id,source)` 去重 | 前缀未登记时计入 `skippedNoSubject` 且不入队，**不编占位 id** |
| `recomputeAfter` | 重放后同步触发该时间窗轨迹重算，结果并入出参并记 `elapsedMs` | 未接入重算能力时如实返回 `status=unavailable` + 原因，**不假装做过**；触发异常同样标 unavailable 并带原因 |

**互斥校验**：`mode=dry-run` 与 `recomputeAfter=true` **同时出现直接 40001 拒绝**。预演不写图，重算读到的仍是重放前的数据，结论与预演对不上；允许它通过等于给调用方一个「我预演了一下，顺便把告警重算了」的错觉。该校验发生在任何副作用之前。

出参在开了联动时追加 `linkage`（全 false 时不出现该字段）：

```json
{ "code":0, "data": {
  "mode":"apply", "sceneId":"service-dispatch", "scanned":37, "replayed":4,
  "items":[ … ],
  "linkage": {
    "positionSource": { "kind":"simulate", "available":true },
    "alertStore": { "enqueued":2, "attempted":3, "duplicates":1, "skippedNoSubject":0,
                    "subjects":[{"subjectType":"TASK","subjectId":"9f2c…"}] },
    "recompute": { "status":"unavailable",
                   "reason":"本服务未接入轨迹重算能力（realtime-service 的 /api/realtime/trajectory/rerun 未配置）" }
  }
}}
```

**告警 pending 队列的边界**：本服务只**入队不消费**。`warning_event` 属 realtime-service（ADR-07 写者边界），graph-service 直接跨库写它会让「图服务写实时库」成为一条绕过边界的链路。消费方（把 pending 转成真正的告警）归 realtime-service，当前队列为进程内实现，重启即清空——不建跨库表是为了避免运维看到 pending 永远不减少而误判成入队坏了。

#### 事件回放配套：解锁失败事件 `POST /api/graph/admin/reset-failed`

鉴权同 `/replay`（`X-Internal-Token` 或 ADMIN 角色）。

Query：`eventKey`（必填，幂等键哈希）。把指定的 `FAILED` 改回 `PENDING`，让下一次重投能重新占位执行。

出参：`{ "code":0, "data": { "eventKey":"9f2c…", "before":"FAILED", "after":"PENDING", "unlocked":true } }`。

三道限制：只认指定 `eventKey`（绝不批量）、只从 `FAILED` 出发（`APPLIED` 永不解锁，已提交的图写入重跑会翻倍）、每次调用写一条 `audit_operation`（`op=RESET_FAILED`）。解锁时清空 `detail`——旧失败原因会误导下一次排障。事件不存在或不是 `FAILED` 返回 40001。

**幂等键是唯一确认者**：回放从 `event_log.event_key` 读出键，经现有 `SceneEventKey.compute` 重算比对，两边不一致时拒绝该条并记 `场景不一致`，不旁路幂等、不改写侧状态机。

错误码：30003（无令牌）、40001（场景/窗口/类型非法）、10001（入参缺失）。

### 4.14 接单者信誉榜 `GET /api/graph/reputation/rank`

鉴权：登录即可。Query：`top`（默认 20，≤100）。出参：

```json
{ "code":0, "data": { "scorer":"reputation-pagerank-v1", "total":120, "items":[
  { "workerId":"WK:3001", "workerName":"李四", "reputation":0.63,
    "ratingQuality":0.92, "pagerankReputation":0.58, "pagerank":0.0412,
    "evidenceCount":7, "coldStart":false, "reasons":["7 次有效履约","评价质量分 0.92","被认可分 0.58"] }
] }}
```

**字段口径**：`ratingQuality` 是有效履约段评价均值，`pagerankReputation` 是传播分按本批最大值归一化，两者独立返回（不合成一个数交付）。`reputation = alpha × pagerankReputation + (1-alpha) × 0.5`，`alpha = min(1, evidenceCount/3)`，只用于排序，保留 4 位小数；`pagerank` 为原始传播分，保留 6 位供对账。`coldStart = evidenceCount < 3`，前端据此提示样本不足。同分按 `workerId` 升序。

错误码：60004（图数据未就绪）、10001（`top` 非法）。

### 4.17 跨场景只读联合查询 `GET /api/graph/cross-scene`

鉴权：登录即可（与 §4.1 同档）。

**跨场景 ≠ 跨租户**。这个接口在一次请求里查多个**场景**，但始终限定在调用方所属的**一个租户**内。租户来自网关注入的 `X-Tenant-Id`，**请求体没有、也不接受任何租户字段**——入参一旦能指定租户，越权就只差改一个字符串。

租户隔离不是本接口新做的判断，而是既有机制的必然结果：节点图 id 由 `GraphIds.apply` 加租户前缀，不同租户的同名节点在存储层就是两个 id。本接口只负责「在同一租户内，按多个场景各自的类型目录分别查询」，不触碰 id 生成。

**入参（Query）**

| 字段 | 必填 | 约束 |
|---|---|---|
| `sceneIds` | 是 | 逗号分隔，1–5 个；重复自动去重；超 5 个返回 42901 |
| `centerType` | 是 | 节点类型标签，在**各自场景内**解析（不同场景可有同名类型，互不影响） |
| `centerId` | 是 | 业务主键 |
| `depth` | 否 | 1–2，默认 1；>2 返回 10001（不放宽 ADR-01） |
| `limit` | 否 | 单场景上限，默认 200、≤500；超限收敛并在出参标 `limitClamped` |
| `asOf` | 否 | ISO-8601 带偏移；为空查当前视图 |

**出参**

```json
{ "code":0, "data": {
  "tenantId":"default", "centerType":"STUDENT", "centerId":"20210001",
  "depth":1, "limit":200, "limitClamped":false, "asOf":null,
  "partial":false, "partialReason":null,
  "scenes":[
    { "sceneId":"campus", "status":"ok", "centerTypeLabel":"Student",
      "centerGlobalId":"S:20210001", "nodeCount":12, "edgeCount":18,
      "limit":200, "limitClampedByBudget":false, "nodes":[…], "edges":[…], "g6":{…} },
    { "sceneId":"service-dispatch", "status":"type-unsupported",
      "error":"场景 service-dispatch 不支持节点类型 STUDENT，可选：Worker/Task/Requester" }
  ],
  "totals": { "requestedScenes":2, "queriedScenes":2, "nodeCount":12, "edgeCount":18, "costMs":31 }
}}
```

**每条数据必须标 `sceneId`**：结果按场景分段而不是混成一个 nodes 数组。混在一起后调用方无法判断某个节点来自哪个业务域，而不同场景的同名类型可能含义完全不同。

**`status` 取值**

| 值 | 含义 |
|---|---|
| `ok` | 查到数据（`nodeCount` 可为 0） |
| `node-not-found` | 该场景里没有这个中心节点。与 §4.1 的 40002 语义一致，但**不中断整批**：一个场景没这个节点，不代表别的场景也没有 |
| `type-unsupported` | 该场景的类型目录里没有 `centerType`。**不复用其它场景的定义**——那会查出含义完全不同的数据 |
| `scene-unavailable` | 场景配置缺失、未启用或被熔断 |
| `failed` | 其它异常，`error` 带原因 |

单个场景失败只影响这一条，其余场景照常返回。跨场景查询的价值就在「一次看到全部场景的情况」，一个场景配错不该让另外几个的信息也拿不到。

**性能约束（三重，缺一不可）**

| 约束 | 默认值 | 触顶行为 |
|---|---|---|
| 场景数 | 5 | 直接拒绝，42901 |
| 单场景 `limit` | 500 | 收敛并标 `limitClamped` |
| 累计节点数 `graph.query.cross-scene-max-nodes` | 1000 | 停止后续场景，标 `partial=true` + `partialReason` |
| 总耗时 `graph.query.cross-scene-timeout-ms` | 2000ms | 停止后续场景，标 `partial=true` + `partialReason` |

后两条是跨场景特有的：单场景都在限内，五个场景加起来仍可能把一次请求拖到秒级以上。触顶时返回已查到的部分并标明「没查完」，比返回一个超时错误更有用。

**权限矩阵**

| 角色 | 可否跨场景 | 说明 |
|---|---|---|
| ADMIN | 是 | 全校范围 |
| TEACHER | 是 | 受 L3 数据范围约束（所授课程相关学生） |
| COUNSELOR | 是 | 受 L3 约束（本班） |
| STUDENT | **否** | 数据范围是 SELF；跨场景查询会绕开按班级/院系的收敛 |

STUDENT 拒绝的理由：单场景查询里学生的 SELF 范围由上层按 studentId 收敛；跨场景一次返回多个业务域的数据，SELF 收敛点会被摊薄。宁可先不给，也不给一个需要逐个场景复核范围的接口。

**错误码**：10001 深度超限、40001 场景列表为空/类型非法/asOf 格式错、42901 场景数超上限、60004 图数据未就绪。

### 4.18 单租户用量 `GET /api/graph/admin/tenants/{tenantId}/usage`

鉴权：同 `/tenants/{tenantId}/quota`，只认内部令牌（`X-Internal-Token`）。用量能反推业务规模，业务 ADMIN 不该看到别的租户的。无令牌 30003。

**用量与上限必须分开读**

| | 含义 | 来源 | 接口 |
|---|---|---|---|
| **用量** | 当前占了多少 | 随业务变化，走 `countNodesOfTenant`（按租户前缀） | 本节 |
| **上限** | 最多能用多少 | 配置，走 `TenantProperties.Quota` | `/tenants/{tenantId}/quota` |

两者混在一个接口里，字段名稍有歧义就会被读反：前端把用量当上限画进度条，或把上限当已用量告警。所以用量字段一律带 `used*` 前缀，上限一律带 `max*` 前缀，**两个接口各自只给自己的那部分**。

**出参**

```json
{ "code":0, "data": {
  "tenantId":"t2",
  "scope":"tenant-usage",
  "usedNodes": 1374,
  "usageAvailable": true,
  "usedTasks": null,
  "taskUsageNote": "任务数未提供：需要 service-dispatch 场景的 task 类型目录且存储支持 countNodesOfType；当前条件不满足，故不下发该值（不按 0 处理）"
}}
```

| 字段 | 语义 |
|---|---|
| `scope` | 固定 `tenant-usage`。显式标注这是单租户用量，不是全库、也不是跨租户汇总 |
| `usedNodes` | 该租户的节点数。**存储不支持按租户计数时为 `null`**，不回落全库数、不按 0 处理 |
| `usageAvailable` | `usedNodes` 是否可得。`false` 时附带 `usageNote` 说明原因 |
| `usedTasks` | 该租户的任务数。类型目录缺失或存储不支持时为 `null`，附 `taskUsageNote` |

**为什么不能拿全库 `counts()` 充数**：那是全库口径（源码注释写明「留给 /actuator 与图未就绪判断」）。用它算逐租户用量时所有租户返回同一个数——改造前实测 default 与 t2 都是 225。这个数对运维判断配额占用毫无意义，比不显示更糟：看起来有数据，实际是错的。

**`withQuota=true`（可选）**：在用量基础上追加 `limits` 段（`maxNodes/maxTasks/maxScenes/maxEventsPerMin/maxLimit`），供运维一屏核对「用了 80 / 上限 100」。上限放在独立的 `limits` 对象里，不摊平到顶层——混在同一层时字段名前缀是唯一区分，而前缀最容易被复制粘贴弄丢。默认 `false`，保持「用量接口只给用量」的单一职责。

**错误码**：30003 无令牌、40005 租户 id 非法（**不静默回落 default**）、40001 tenantId 为空、50000 读取失败。

> **字段口径**：`/tenants/overview` 的逐租户字段为 `usedNodes`/`usedEdges`，按租户统计。`edgeCount` 无按租户存储方法时给 `null`，不给全库数；`aggregate` 同理：有任一租户数不出来时汇总为 `null`，避免出现偏小的数让人以为配额还宽裕。


---

### 4.15 单个接单者信誉 `GET /api/graph/reputation/worker/{workerId}`

鉴权：登录即可。`workerId` 支持带前缀（`WK:3001`）与裸 id 两种写法。出参为 §4.14 `items` 中的单个对象结构。错误码：40002（接单者不存在）、60004（图数据未就绪）。

### 4.19 接单闭环写接口 `POST /api/graph/order/*`

与只读的 `/api/graph/recommend/match` 配套：匹配告诉前端"推给谁"，本节负责"真的发出去、真的接、真的完成、真的评价"。缺了这一半，接单页只能看不能做。

鉴权：会话级（登录即可）。谁发布、谁接单由请求体里的 `requesterId`/`workerId` 声明，网关已按 `X-User-Id` 做数据范围控制；不额外挂内部令牌——接单是业务动作，不是运维操作。

入参统一为 JSON 对象（不用 DTO：字段与场景事件体一一对应，将来随场景扩展会变，写成 DTO 等于把当前字段固化到编译期）。取值校验集中在 `OrderStoryService`。

| 接口 | 必填字段 | 说明 |
|:--|:--|:--|
| `POST /api/graph/order/publish` | taskId、requesterId、skillCode | 发布任务；可选 budget、areaCode、lng、lat、occurredAt |
| `POST /api/graph/order/accept` | taskId、workerId | 接单；可选 quotePrice、occurredAt |
| `POST /api/graph/order/complete` | taskId、workerId | 完成；可选 costSeconds、finishedAt |
| `POST /api/graph/order/review` | taskId、reviewerRole、reviewerId、workerId | 评价；可选 stars、punctual、attitude、occurredAt |
| `POST /api/graph/order/cancel` | taskId、requesterId | 取消；可选 reason、occurredAt |
| `GET /api/graph/order/{taskId}/status` | — | 任务当前状态：前端刷新后据此决定按钮可用性 |

出参统一为 `{ "code":0, "data": { ... } }`。错误码：40002（任务或接单者不存在）、40009（状态不允许该操作）、60004（图数据未就绪）。


---

### 4.20 图算法、节点目录与位置源接口


| 接口 | 用途 |
|:--|:--|
| `POST /api/graph/algo/pagerank` | 全图 PageRank，返回节点影响力排序 |
| `POST /api/graph/algo/lpa` | 标签传播社群发现 |
| `POST /api/graph/algo/wcc` | 弱连通分量 |
| `GET /api/graph/admin/node-catalog/stats` | 节点规模与按类型分布（内部令牌），图谱页据此标注哪些实体类型已有数据 |
| `GET /api/graph/scene/position-source/status` | 当前位置源类型与健康状态（只读） |
| `GET /api/graph/scene/position-source/probe` | 探测位置源连通性（只读） |
| `GET /api/graph/scene/position-source/trajectory` | 指定实体的轨迹查询（只读） |
| `GET /api/graph/scene/position-source/order-route` | 订单配送路线查询（只读） |

鉴权：`admin/node-catalog/stats` 走内部令牌；位置源四条为登录只读，不返回任何密钥值。

**三个算法接口是 POST 而不是 GET**：调用会按当天（或 `bizDate` 指定日）的图重算一遍并落库到算法结果表，再返回本次写入的行数，不是只读查询。用 GET 表达会让人误以为可以随便轮询，而每次调用都是一次全图计算加一批写入。可选 Query 参数 `bizDate`（`yyyy-MM-dd`），缺省取当天。

## 5. realtime-service（实时计算与预警）· :8085

权限点前缀：`realtime:*`。**WebSocket 只由 notification-service 持有（ADR-18）**，本服务只发 Kafka 事件。

### 5.1 预警列表 `GET /api/realtime/warnings`

Query：`page`、`size`、`status`（PENDING|FOLLOWING|CLOSED）、`level`、`classId`、`studentId`。
**数据范围**：COUNSELOR 强制本班（L3 数据范围层）。
出参 records：

```json
{ "warningId": 9001, "studentId": 20210001, "studentName": "张三", "className": "软工2101",
  "ruleCode": "LOW_CONSUME_3D", "level": "HIGH", "status": "PENDING",
  "occurredAt": "2026-11-23 00:05:12", "detail": { "days": ["2026-11-20","2026-11-21","2026-11-22"], "amounts": ["8.50","6.00","0.00"] } }
```

### 5.2 预警详情 `GET /api/realtime/warnings/{warningId}` — 含跟进记录数组 `followUps[]`。错误码 40004。

### 5.3 预警跟进 `PUT /api/realtime/warnings/{warningId}/follow`

入参 `{ "remark": "已电话联系", "nextFollowAt": "2026-11-30 10:00:00", "version": 1 }`。
状态机：`PENDING → FOLLOWING → CLOSED`。
出参 `{ "code":0, "data": { "status":"FOLLOWING", "version":2 } }`。错误码：40004、40005（已 CLOSED）、30002。

### 5.4 预警关闭 `PUT /api/realtime/warnings/{warningId}/close`

入参 `{ "remark": "已解决", "version": 2 }`。出参 status=CLOSED。错误码：40004、40005。

### 5.5 图书馆入馆实时 `GET /api/realtime/lib-gate`

Query：`hours`（默认 24，≤72）。
出参：`{ "code":0, "data": { "unit":"hour", "points":[ {"hour":"2026-11-23 20:00","count":183} ], "currentHour":183, "dataAsOf":"2026-11-23 21:10:00" } }`。
**窗口**：Flink TUMBLE 1h 窗口。

### 5.6 实时排行榜 `GET /api/realtime/rank/{type}`

`type` ∈ `course|club`。Query：`top`（默认 10，≤50）。
出参：`{ "code":0, "data": [ { "rank":1, "id":1001, "name":"高等数学", "score":9821, "trend":"up" } ], "dataAsOf":"…" }`。
**存储**：Redis ZSET `rank:course` / `rank:club`。

### 5.7 预警规则管理 `GET|PUT /api/admin/realtime/rules`

`GET` 出参：`{ "code":0, "data":[ { "ruleCode":"LOW_CONSUME_3D", "ruleName":"连续3天低消费", "enabled":true, "params":{"days":3,"amount":"10.00","timezone":"Asia/Shanghai"} } ] }`。
`PUT` 入参同结构；**参数变更落 MySQL `warning_rule`，Flink 作业每 60s 拉取生效**。错误码：10001、30001。

### 5.8 实时指标汇总 `GET /api/realtime/metrics`

出参：`{ "code":0, "data": { "todayConsumeTotal":"128900.50", "activeStudentCount":8342, "warningCount":37, "dataAsOf":"…" } }`。

### 5.9 轨迹异常告警的判定与落库

本服务不提供轨迹告警的查询接口，只有 §5.9.1 的按时间窗重跑。告警由实时作业判定后落 `warning_event`，与运维审计 `audit_operation` 分开。

一条告警的结构：

```json
{ "warningId":"WT-20261127-000123", "ruleCode":"TRAJECTORY_DEVIATION", "level":"HIGH",
  "subjectType":"COURIER", "subjectId":"CR:1001",
  "occurredAt":"2026-11-27T10:15:32+08:00",
  "window": { "from":"2026-11-27T10:05:00+08:00", "to":"2026-11-27T10:15:32+08:00" },
  "geofence": { "fenceCode":"GF_CBD_A", "centerLng":116.4012, "centerLat":39.9099, "radiusM":800 },
  "deviation": { "maxDistanceM":1240.5, "pointsOut":4, "thresholdM":500 },
  "evidence": { "points":[
    { "lng":116.4121, "lat":39.9188, "at":"2026-11-27T10:11:00+08:00", "accuracyM":10 }
  ], "source":"mock", "sourceDetail":"simulate seed=20261126 device=3" },
  "dedupKey":"TRAJECTORY_DEVIATION|CR:1001|GF_CBD_A|2026112710" }
```

**落库字段纪律**：`geofence` 在偏离与超速场景下为 `null`，不填占位串；`evidence.points` 最多 10 条，超出按时间等距抽样；`dedupKey` 按小时桶，同一主体同一围栏一小时最多一条，避免持续偏离刷出几十条；落库内容不含手机号、证件号等身份明文。`level` 沿用 `WarningLevel`，不新增级别。

**判定说明**：偏离按点到折线的垂直距离，默认 `500m` 连续 `3` 点；超速按隐含速度 `30m/s`，位移大于 `2000m` 且间隔小于 `10s` 标 `suspectedDrift` 降级，不直接判违规。四类阈值落 `warning_rule.params_json` 可配置，改阈值同时换 `scorer` 版本标识。位置源不健康（`healthy()=false`）时静默、只发运维告警，不产出业务告警。只支持圆形围栏（`radiusM` + 中心点），多边形不在本次范围。

**与审计/回放边界**：轨迹事件走 `event_log`，可在 `/api/graph/audit/events` 按 `eventType=COURIER_LOCATED` 查元数据，但表内没有事件体，查不到原始轨迹；回放 `/api/graph/admin/replay` 只重投事件，**不触发轨迹重算**——告警是窗口产物，重算需重跑作业指定时间窗，本次不提供。

#### 5.9.1 轨迹告警重跑（内部）`POST /api/realtime/trajectory/rerun`

鉴权：`X-Internal-Token` 或 ADMIN 角色，与 `/api/graph/admin/**` 同档。对已关闭窗口的轨迹做按时间窗重算，供回放后补算告警。

入参：`{ "from":"2026-11-27T10:00:00+08:00", "to":"2026-11-27T11:00:00+08:00", "ruleCodes":["TRAJECTORY_DEVIATION"], "mode":"dry-run" }`。`mode` 取 `dry-run` 或 `apply`，两者共用同一判定路径，`from`/`to` 窗口上限 31 天。

出参：`{ "code":0, "data": { "mode":"dry-run", "scanned":320, "wouldCreate":2, "skipped":318 } }`。单条失败不中断整批，重复计算按 `dedupKey` 抑制，不重复落库。

**服务归属**：本节路径实现在 realtime-service，**不挂在 graph-service 下**——重跑读写的都是本服务的 `warning_event`，挂到图服务会让「图服务写实时库」成为一条绕过 ADR-07 写者边界的新链路。

- **入参扩展**：`subjectIds[]`（可选，缺省用采样点来源的主体清单）、`fences[]`（可选，字段名与告警出参的 `geofence` 块一致，可直接把一条历史告警的围栏贴回来复算；仅圆形，多边形返回 10001）、`samples`（可选，`{subjectId: [{at, lng, lat, speedMps?}]}`，用于"阈值改了拿同一段轨迹复算"）、`tenantId`（可选，缺省 `default`；跨租户必须显式传，不接受从 `X-Tenant-Id` 头静默推断）。
- **`mode` 缺省为 `dry-run`**：默认写库的接口一旦被误调就是数据污染。
- **出参扩展**：除 `mode/scanned/wouldCreate/skipped` 外补 `tenantId/from/to/sampleSource/samples/created/counts/items`。`created` 只在 `apply` 有意义（dry-run 恒 0），不与 `wouldCreate` 混用；`counts` 是三态计数 `{NEW, DUPLICATE, NOT_ANOMALY}`；`sampleSource` 取 `inline`（请求内联点）/`none`（未接来源且未带点）/`memory` 等实现标识——`wouldCreate=0` 在两种来源下含义完全不同（"这段真没事" vs "没有数据可算"）。
- **去重键来源**：从 `warning_event.detail_json` 读出已发告警的 `dedupKey`，**不按 `(rule_code, bucket)` 反拼**——键格式在判定侧有四种形状（带围栏码 / 不带 / 滞留 / 横跳），反拼等于维护第二份格式定义。
- **阈值来源**：每次重跑按库内 `warning_rule.params_json`（`TRAJECTORY_DEVIATION` 行）重建判定器，读不到回退出厂默认值。用启动时快照会让"改完参数重跑结果不变"，比不提供重跑更误导。
- **采样点来源未接**：本服务没有轨迹时序表，位置数据的真实归属方是位置源与图侧。默认实现返回空，此时如实报告 `scanned=0`、不产出任何告警；用编造的点算出来的异常比"没有数据"危害大得多。
- **网关规则**：`/api/realtime/trajectory/rerun` 精确路径 `internalOnly`（order 6），**不用 `/api/realtime/trajectory/**` 通配**——通配会把本服务将来加在同一前缀下的登录只读接口一起锁成内部接口，届时排查要绕回网关配置。

---

### 5.10 可解释风险预测 `GET /api/realtime/risk/{studentId}`

鉴权：已登录。数据范围与预警列表同口径——SELF 只能查本人（查他人 30002），ADMIN 全校。

**出参**

```json
{ "code":0, "data": {
  "studentId": 20210001, "riskScore": 62.35, "riskLevel": "MEDIUM",
  "assessable": true, "coverage": 1.0, "modelVersion": "rule-v1",
  "note": "规则评分（rule-v1）：权重为人工先验，非训练所得；…",
  "factors": [
    { "feature":"consume_avg30d", "label":"近30天日均消费", "value":3.00, "baseline":10.00,
      "deviation":0.7000, "contribution":24.50, "weight":0.35 },
    { "feature":"fail_course_count", "label":"挂科门数", "value":2, "baseline":0,
      "deviation":0.6667, "contribution":20.00, "weight":0.30 },
    { "feature":"gpa", "label":"绩点", "value":1.00, "baseline":2.00,
      "deviation":0.5000, "contribution":7.50, "weight":0.15 }
  ]
}}
```

**字段语义（不可含糊的三处）**

| 字段 | 语义 |
|---|---|
| `riskScore` | 0–100。**不具备评估条件时为 `null` 而不是 0**——0 分会被读成「最安全」，正好把最需要关注的人静默放过 |
| `assessable` | 是否具备评估条件；`false` 时 `factors` 为空、`note` 说明是「没有画像记录」还是「有记录但特征全空」，两者处置动作不同 |
| `coverage` | 已观测特征占总权重的比例 0–1。分数按已观测权重归一，缺特征不会自动降分；因此覆盖率必须单独暴露，否则「证据少」会被误读成「风险低」 |

**评分口径（rule-v1，纯规则，非训练模型）**

- 每个特征算偏离度：越过基准后按满量程线性归一，到满量程封顶为 1，优于基准时为 0（不产生负贡献）。
- 贡献 = 权重 × 偏离度 × 100；`factors` 按贡献降序取前 3。
- 权重与基准：消费 0.35（基准 10.00 元，与 §5.1 的 10.00 元口径一致）、挂科 0.30（基准 0，越高越危险）、绩点 0.15（基准 2.00）、入馆 0.12、登录 0.08（基准均为 3 次）。
- 等级切分：≥70 HIGH、≥40 MEDIUM、其余 LOW；改权重或基准必须递增 `modelVersion`。

**为什么不是 ML 模型**：训练需要「特征 + 是否真的出过事」的标注样本。实测画像宽表 `student_portrait` 仅 2 行、`warning_event` 0 行，任何在此之上训练出的 AUC 都是噪声。核算方法与判据见 `docs/数据真实性审计.md`。数据量达标后再切换到 MLlib，接口形状不变。

**规则兜底保留**：§5.1 的「连续 3 天低消费」阈值告警不因本接口改变，风险分是额外的一层可解释排序信号。

**数据来源**：`campus_user.student_portrait`，经独立只读数据源读取（`PORTRAIT_DB_URL` 等环境变量注入）。跨库直接 JOIN 违反既定原则，因此不并进主库连接。

---

## 6. ai-service（本地大模型）· :8086

权限点前缀：`ai:*`。**四层校验为强制约束，必须实现，不得绕过。**

### 6.1 NL2SQL `POST /api/ai/nl2sql`

鉴权：已登录，权限点 `ai:nl2sql:use`。

**入参**

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| question | string | ✅ | 5–200 字中文自然语言问句 |
| maxRows | int | ❌ | 默认 200，上限 1000（**硬上限，超限截断**） |

**出参**

```json
{ "code": 0, "data": {
  "sql": "SELECT dept_name, COUNT(*) c FROM v_student_portrait GROUP BY dept_name ORDER BY c DESC LIMIT 200",
  "columns": ["dept_name", "c"],
  "rows": [ ["计算机学院", 3201] ],
  "rowCount": 1, "execMs": 87, "truncated": false,
  "chartSuggestion": { "type": "bar", "x": "dept_name", "y": "c" },
  "explanation": "各学院学生人数分布",
  "modelUsed": "qwen2.5:7b-instruct-q4_K_M"
}}
```

**四层安全校验（任一失败即拒绝）**

| 层 | 规则 | 失败码 |
|---|---|---|
| L1 词法 | 必须 SELECT 开头；禁止分号、双横线注释、块注释；禁止 INSERT / UPDATE / DELETE / DROP / ALTER / TRUNCATE / CREATE / GRANT / REVOKE / LOAD / OUTFILE | 60002 |
| L2 表白名单 | FROM/JOIN 后的表名必须 ∈ 8 个白名单视图；禁止 `campus_auth.*`、`*_log` | 60002 |
| L3 结构 | 单语句；UNION 禁止；子查询嵌套 ≤2 层 | 60002 |
| L4 执行 | `statement_timeout=10000ms`；LIMIT 强制 ≤1000；只读连接账号 | 60003 |

**其他错误码**：60001 模型不可用、60003 超时（含降级 3B 后仍失败）、10001 问句非法。
**日志**：写 `campus_ai.nl2sql_log`（question / sql / exec_ms / row_count / error / model_used）。

### 6.2 人才画像报告 `POST /api/ai/portrait/{studentId}`

鉴权：已登录 + 数据范围（学生只能查自己）。
出参：

```json
{ "code": 0, "data": {
  "studentId": 20210001, "generatedAt": "2026-11-23 21:12:03",
  "summary": "该生学业表现稳定，实践参与度高……",
  "highlights": ["GPA 3.42 位于专业前 20%", "近 90 天借阅 8 本，阅读习惯良好"],
  "suggestions": ["建议参与学科竞赛提升实践能力", "可尝试跨院系选修数据类课程"],
  "metricsSnapshot": { "gpa": 3.42, "potentialScore": 78.40, "activityLevel": "HIGH" },
  "dataAsOf": "2026-11-23 02:15:00",
  "disclaimer": "本报告由 AI 基于历史数据生成，仅供参考，不作为学业评价依据。",
  "modelUsed": "qwen2.5:7b-instruct-q4_K_M"
}}
```

**约束**：Prompt 只注入 §2.3 的真实指标，**禁止模型自行生成数字**；`disclaimer` 字段必填且前端必须展示。
错误码：40002、30002、60004 画像未就绪、60001、60003。

### 6.3 内容审核 `POST /api/ai/moderate`

**内容审核降级为静态敏感词 + 人工复核，不新建社区服务。**

入参 `{ "text": "…", "scene": "SIGNATURE|NOTICE|OTHER" }`。
出参：

```json
{ "code": 0, "data": {
  "riskLevel": "LOW", "hitWords": [], "sentiment": "NEUTRAL",
  "suggestion": "PASS", "needManualReview": false, "engine": "STATIC_WORDS"
}}
```

**说明**：`engine` 默认 `STATIC_WORDS`（本地敏感词表，毫秒级）；可选增强 `LLM`（仅管理员后台手动触发，避免占用推理并发）。`suggestion` ∈ `PASS|REVIEW|REJECT`，**只做建议，不自动阻断**（只做辅助判定）。

### 6.4 校园活跃度周报 `POST /api/ai/weekly-report`

鉴权：ADMIN，权限点 `ai:report:weekly`。
入参 `{ "weekStart": "2026-11-16", "scope": "ALL" }`。
出参：`{ "code":0, "data": { "title":"2026年第47周校园活跃度周报", "sections":[ {"heading":"整体活跃度","content":"…"} ], "conclusion":"…", "dataAsOf":"…", "modelUsed":"…" } }`。错误码：10001、60001、60003。

### 6.5 模型状态 `GET /api/ai/status`（ADMIN）

出参：`{ "code":0, "data": { "primary":"qwen2.5:7b-instruct-q4_K_M", "fallback":"qwen2.5:3b-instruct-q4_K_M", "primaryHealthy":true, "activeModel":"qwen2.5:7b-instruct-q4_K_M", "concurrencyLimit":2, "queueSize":0, "gpuMemUsedMb":4820 } }`。

---

## 7. notification-service（通知与 WebSocket）· :8087

权限点前缀：`notify:*`。**唯一持有 WebSocket 连接（ADR-18）。**

### 7.1 WebSocket 连接 `ws://host/ws/notify?token=<jwt>`

**握手**：query 带 jwt，服务端校验（复用 auth 校验逻辑，走 Redis 缓存不查库）。
**下行消息统一结构**

```json
{ "msgType": "WARNING|NOTICE|SYSTEM", "msgId": "uuid", "timestamp": 1795438800000,
  "payload": { "title": "困难学生预警", "content": "张三连续 3 天消费低于 10 元", "level": "HIGH", "bizId": 9001 } }
```

**允许来源**：由环境变量 `NOTIFY_WS_ALLOWED_ORIGINS`（逗号分隔的完整 Origin，支持 Ant 通配如 `http://192.168.1.*:*`）注入，不再写死 localhost。未配置时浏览器握手一律 403，服务端日志点名该变量；不带 Origin 的非浏览器客户端不受限制。
**心跳**：客户端每 25s 发 `{"type":"PING"}`，服务端回 `{"type":"PONG"}`；60s 无心跳断开。
**重连**：客户端断线重连后调 §7.3 拉未读补偿。
**连接上限**：200（项目规模足够，full/lite 一致）。

### 7.2 消息列表 `GET /api/notify/messages`

Query：`page`、`size`、`read`（true/false）、`msgType`。
出参 records：`{ msgId, msgType, title, content, read, createdAt, bizId }`。

### 7.3 未读数 `GET /api/notify/unread-count`

出参：`{ "code":0, "data": { "total": 5, "byType": { "WARNING": 2, "NOTICE": 3, "SYSTEM": 0 } } }`。存储：Redis Hash `notify:unread:{userId}`。

### 7.4 标记已读 `PUT /api/notify/messages/{msgId}/read` — 出参 `{ "code":0, "data": { "unreadTotal": 4 } }`。

### 7.5 全部已读 `PUT /api/notify/messages/read-all` — 入参 `{ "msgType": "NOTICE" }`（可选，缺省全部）。

### 7.6 发送通知（内部/管理员）`POST /api/notify/send`

鉴权：ADMIN 或内部 token。入参：

```json
{ "templateCode": "WARNING_NOTIFY", "receiverIds": [20210001], "channels": ["INBOX","WS"],
  "vars": { "studentName": "张三", "days": 3 } }
```

出参：`{ "code":0, "data": { "sendId": "n-001", "accepted": 1, "channelResult": { "INBOX":"OK", "WS":"OK", "EMAIL":"SKIPPED" } } }`。
**说明**：邮件渠道在 lite 档默认 `SKIPPED`（无 SMTP，仅记录不阻塞主流程）。

### 7.7 模板管理 `GET|PUT /api/admin/notify/templates`

`GET` 出参：`{ "code":0, "data":[ { "templateCode":"WARNING_NOTIFY", "title":"预警通知", "content":"…", "channels":["INBOX","WS"], "source":"NACOS", "updatedAt":"…" } ] }`。
`PUT` 改后写 Nacos，**动态刷新无需重启**。

---

## 8. file-service（文件）· :8088

权限点前缀：`file:*`。约束见 ADR-14：单文件 ≤10MB、类型白名单、单用户配额 200MB。

### 8.1 上传 `POST /api/files/upload`（multipart/form-data）

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| file | binary | ✅ | ≤10MB；jpg/jpeg/png/webp/pdf/doc/docx/xls/xlsx |
| bizType | string | ✅ | `AVATAR|ATTACHMENT|EXPORT` |
| bizId | string | ❌ | 业务主键 |

出参：

```json
{ "code": 0, "data": {
  "fileId": 1234, "fileName": "avatar.png", "size": 204800, "mimeType": "image/png",
  "url": "http://host:9000/campus-file/avatar/20210001/1234.png?X-Amz-Signature=…",
  "thumbUrl": "…/1234_thumb.png", "expiresIn": 86400
}}
```

**错误码**：40007 类型不支持、40008 文件过大、40006 配额超限、10001。
**副作用**：图片自动压缩（长边 ≤1920）+ 生成 200×200 缩略图（ADR-14）。

### 8.2 下载/签名 URL `GET /api/files/{fileId}/url`

Query：`expiresIn`（默认 3600，≤86400）。出参 `{ "code":0, "data": { "url":"…", "expiresIn":3600 } }`。
**防盗链**：MinIO 预签名 URL + Referer 校验。错误码：404、40006。

### 8.3 删除 `DELETE /api/files/{fileId}` — 仅上传者或 ADMIN。错误码：30002、404。

### 8.4 配额查询 `GET /api/files/quota` — 出参 `{ "code":0, "data": { "usedBytes": 10485760, "limitBytes": 209715200, "fileCount": 12 } }`。

---

## 9. analytics-service（数据分析与大屏）· :8089

权限点前缀：`analytics:*`。**跨服务聚合只读，不直连他库（需求模型 R-36）。**

### 9.1 大屏总览 `GET /api/analytics/screen/overview`

出参（一次拉全屏，减少请求数）：

```json
{ "code": 0, "data": {
  "kpi": { "studentTotal": 20000, "activeToday": 8342, "warningToday": 37, "avgPotential": 71.3 },
  "growthTrend": [ { "date": "2026-11-01", "count": 19800 } ],
  "deptDistribution": [ { "deptName": "计算机学院", "count": 3201, "ratio": 0.16 } ],
  "hotCourses": [ { "courseName": "高等数学", "pagerank": 0.0182, "studentCount": 1203 } ],
  "activityHeatmap": [ { "deptName": "计算机学院", "grade": 2021, "value": 0.82 } ],
  "graphSummary": { "nodeCount": 31200, "edgeCount": 156000, "communities": 12 },
  "realtimeWarnings": [ { "warningId": 9001, "studentName": "张三", "level": "HIGH", "occurredAt": "2026-11-23 00:05:12" } ],
  "dataAsOf": { "portrait": "2026-11-23 02:15:00", "realtime": "2026-11-23 21:10:00" }
}}
```

**说明**：`dataAsOf` 分项标注（ADR-09：画像 T+1、实时数据实时）。
**性能**：P95 ≤2s；实现必须并行 Feign（user/graph/realtime 三路 `CompletableFuture`）+ Redis 缓存 60s。

### 9.2 专项统计 `GET /api/analytics/stats/{metric}`

`metric` ∈ `student-growth|dept-distribution|course-popularity|activity-heatmap|warning-trend|consume-trend`。
Query：`from`、`to`（默认近 30 天）、`granularity`（day|week|month）。
出参：`{ "code":0, "data": { "metric":"…", "series":[ {"x":"2026-11-01","y":19800} ], "dataAsOf":"…" } }`。

### 9.3 导出报表 `POST /api/analytics/export`

鉴权：ADMIN，权限点 `analytics:export`。

**入参**

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| reportType | string | ✅ | `STUDENT_PORTRAIT|WARNING_LIST|COURSE_RANK|DEPT_STATS` |
| format | string | ✅ | `XLSX|PDF` |
| params | object | ❌ | 过滤条件（deptId、classId、时间区间） |
| async | bool | ❌ | 默认 false；>5 万行**强制异步**（ADR-04） |

**出参（同步，≤5 万行）**

```json
{ "code": 0, "data": { "fileId": 2001, "fileName": "学生画像_20261123.xlsx", "size": 1048576, "downloadUrl": "…", "rowCount": 20000 } }
```

**出参（异步）**：`{ "code":0, "data": { "taskId":"exp-001", "status":"RUNNING", "pollUrl":"/api/analytics/export/exp-001" } }`。

**错误码**：40009 并发导出过多（>2）、10001、30001。
**实现约束（ADR-04）**：Excel=**EasyExcel**（流式写，10 万行上限）；PDF=**OpenPDF**（避开 iText AGPL）；金额 2 位小数；时间 `yyyy-MM-dd HH:mm:ss`；中文字体嵌入（思源黑体）。

### 9.4 导出任务查询 `GET /api/analytics/export/{taskId}`

出参：`{ "code":0, "data": { "taskId":"exp-001", "status":"SUCCESS", "fileId":2002, "downloadUrl":"…", "rowCount":80000, "finishedAt":"…" } }`。status ∈ RUNNING|SUCCESS|FAILED。

### 9.5 PDF 前端兜底说明

允许「前端 jsPDF」作为 PDF 备选。若后端 OpenPDF 未就绪，前端可用 `html2canvas + jsPDF` 生成（**仅限 ≤1000 行**的图表页），大数据量必须走后端异步。此条给出前端实现自由度，不改变接口契约。

---

## 10. 接口清单汇总（9 个业务服务 · 共 113 个 REST 对外接口 + 15 个内部接口 + 1 个 WebSocket）

| 服务 | 对外 | 内部 | 接口 |
|---|---|---|---|
| auth-service | 12 | 0 | register、login、refresh、logout、permissions、devices、devices/{deviceId}(DELETE)、admin/users、admin/users/{id}/status、admin/users/{id}/force-logout、admin/roles/{code}/permissions、admin/permissions |
| user-service | 11 | 0 | users/me(GET)、users/me(PUT)、{studentId}/portrait、{studentId}/tags、me/classmates、students、students/{studentId}、behavior、warnings/{warningId}/follow、admin/portrait/weights(GET)、admin/portrait/weights(PUT) |
| data-service | 9 | 0 | overview、jobs、jobs/{jobName}/trigger、quality/{bizDate}、dict/tables、ods/students、ods/consume、ods/counts、portrait/readiness/{bizDate} |
| graph-service | 38 | 13 | graph、graph/cross-scene、nodes、student/{id}/tags、rank/courses、communities、recommend/courses、recommend/clubs、recommend/match、match/bilateral、sync、overview、audit/summary、audit/events、audit/sync、audit/duplicates、reputation/rank、reputation/worker/{id}、algo/pagerank、algo/lpa、algo/wcc、scene/current、scene/list、scene/model、scene/audit、scene/verify、scene/switch、scene/rollback、scene/position-source/status、scene/position-source/probe、scene/position-source/trajectory、scene/position-source/order-route、order/publish、order/accept、order/cancel、order/complete、order/review、order/{taskId}/status；内部 13：admin/demo、admin/import、admin/clear、admin/replay、admin/replay/verify-stable、admin/reset-failed、admin/backfill-observed-at、admin/node-catalog、admin/node-catalog/stats、admin/tenants/overview、admin/tenants/guards、admin/tenants/{tenantId}/quota、admin/tenants/{tenantId}/usage |
| realtime-service | 13 | 1 | warnings、warnings/{id}、warnings/{id}/follow、warnings/{id}/close、lib-gate、rank/{type}、metrics、risk/{studentId}、dev/simulate、dev/rank-seed、dev/libgate-seed、admin/realtime/rules(GET)、admin/realtime/rules(PUT)；内部 1：trajectory/rerun |
| ai-service | 11 | 0 | nl2sql、portrait/{id}、moderate、weekly-report、status、temporal-qa、vector/run、vector/inspect、vector/eval-set、agent、agent/tools |
| notification-service | 7 | 1 | messages、unread-count、messages/{id}/read、read-all、send、admin/notify/templates(GET)、admin/notify/templates(PUT)；内部 1：internal/stats |
| file-service | 7 | 0 | upload、{id}/url、{id}/meta、{id}(DELETE)、quota、status、raw/** |
| analytics-service | 5 | 0 | screen/overview、stats/{metric}、export、export/{taskId}、export/download/{fileId} |
| api-gateway | — | — | 仅路由，无自有业务接口；提供 /doc.html 聚合文档 |
> **计数口径**：表格两列都是 REST 端点；notification-service 的 `ws(WebSocket)` 是独立入口 1 个，不计入任何一列。
>
> **怎么算的**（可复核，本节数字即按此法重跑得到）：
> 1. 遍历 `backend/*/src/main/java/**/*Controller.java`，把类级 `@RequestMapping` 前缀与方法级 `@(Get|Post|Put|Delete|Patch)Mapping` 拼成完整路径；注解可能写成全限定名（`@org.springframework.web.bind.annotation.GetMapping`），正则要允许包名前缀，否则会漏计；
> 2. 同一 `方法+路径` 去重（避免重载或正则重复匹配）；
> 3. 内部端点判定：路径以 `/api/graph/admin/` 或 `/api/notify/internal/` 开头，或等于 `/api/realtime/trajectory/rerun`；
> 4. 其余计为对外。
>
> 数字随并行开发漂移，任何时刻的准确值都以按上述方法重跑为准，不要照抄本节。
>
> 契约版本：**v1.0（冻结于 2026-11-23）**

