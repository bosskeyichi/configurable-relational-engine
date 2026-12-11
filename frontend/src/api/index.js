import service, { request } from '@/utils/request'
import * as mock from '@/utils/mock'

/**
 * 接口定义严格对应 docs/API契约.md v1.0（frozen 2026-11-23）。
 * 每个方法第二个参数是演示数据工厂（VITE_DATA_MODE=auto 时后端不可用自动降级）。
 * 路径改动必须先走 docs/架构设计.md §11 契约变更记录 CC-00x。
 */

// ============ 1. auth-service · :8081 ============
export const authApi = {
  // §1.1 注册（匿名，学生自助只允许 STUDENT）
  register: (data) => service.post('/auth/register', data),
  // §1.2 登录（匿名）
  login: (data) => request({ url: '/auth/login', method: 'post', data }, () => mock.mockLogin(data)),
  // §1.3 刷新（匿名，refreshToken 一次性轮换）— 由拦截器内部调用，此处保留显式入口
  refresh: (refreshToken) => service.post('/auth/refresh', { refreshToken }),
  // §1.4 登出
  logout: () => service.post('/auth/logout'),
  // §1.5 本人权限（路由守卫与菜单渲染依赖，ADR-06）
  permissions: (user) => request({ url: '/auth/permissions', method: 'get' }, () => mock.mockPermissions(user)),
  // §1.6 管理员 · 用户分页
  adminUsers: (params) =>
    request({ url: '/admin/users', method: 'get', params }, () => mock.mockAdminUsers(params?.page, params?.size, params)),
  // §1.7 禁用/启用
  setUserStatus: (userId, status) => service.put(`/admin/users/${userId}/status`, { status }),
  // §1.8 强制下线
  forceLogout: (userId) => service.post(`/admin/users/${userId}/force-logout`),
  // §1.9 角色权限配置
  updateRolePermissions: (roleCode, payload) => service.put(`/admin/roles/${roleCode}/permissions`, payload)
}

// ============ 2. user-service · :8082 ============
export const userApi = {
  // §2.1 本人资料
  me: () => request({ url: '/users/me', method: 'get' }, () => mock.mockProfile()),
  // §2.2 更新本人资料（signature 需过 §6.3 moderate）
  updateMe: (data) => service.put('/users/me', data),
  // §2.3 画像（ADR-09：必须展示 dataAsOf）
  portrait: (studentId) =>
    request({ url: `/users/${studentId}/portrait`, method: 'get' }, () => mock.mockPortrait(studentId)),
  // §2.4 画像标签
  tags: (studentId) => request({ url: `/users/${studentId}/tags`, method: 'get' }, () => mock.mockTags()),
  // §2.5 可能认识的人（Feign → graph-service）
  classmates: (limit = 10) => request({ url: '/users/me/classmates', method: 'get', params: { limit } }, () => mock.mockClassmates(limit)),
  // §2.6 行为埋点（异步、允许丢）
  behavior: (data) => service.post('/users/behavior', data).catch(() => null),
  // §2.7 学生分页（TEACHER/COUNSELOR/ADMIN，L3 数据范围后端强制）
  students: (params) =>
    request({ url: '/users/students', method: 'get', params }, () => mock.mockStudents(params?.page, params?.size, params)),
  // §2.8 预警跟进记录（与 §5.3 同义，前端统一用 realtimeApi.follow）
  followWarning: (warningId, data) => service.post(`/users/warnings/${warningId}/follow`, data),
  // §2.9 画像权重（GET/PUT，Nacos 热刷，五项和必须 = 1.00）
  getWeights: () => request({ url: '/admin/portrait/weights', method: 'get' }, () => mock.mockWeights()),
  updateWeights: (data) => service.put('/admin/portrait/weights', data)
}

// ============ 3. data-service · :8083 ============
export const dataApi = {
  // §3.1 数据概览（含 lagSeconds，验证 CDC ≤60s）
  overview: () => request({ url: '/data/overview', method: 'get' }, () => mock.mockDataOverview()),
  // §3.2 湖仓作业列表
  jobs: (params) => request({ url: '/data/jobs', method: 'get', params }, () => mock.mockJobs()),
  // §3.3 手动触发作业（ADMIN）
  triggerJob: (jobName, bizDate) => service.post(`/data/jobs/${jobName}/trigger`, bizDate ? { bizDate } : {}),
  // §3.4 数据质量报告
  quality: (bizDate) => request({ url: `/data/quality/${bizDate}`, method: 'get' }, () => mock.mockQuality(bizDate)),
  // §3.5 数据字典（仅供 ai-service 提示词注入）
  dict: () => service.get('/data/dict/tables')
}

// ============ 4. graph-service · :8084（Neo4j 唯一写者）============
export const graphApi = {
  // §4.1 图谱数据（depth 1–2 硬限制 → 图查询 ≤1s）
  // asOf 为空表示看当前图；传了时刻就只看那一刻有效的边（§4.1 asOf 语义）
  /* silent 只在「探测」场景用：图谱页进入时会用 centerType=TASK 探一次
   * 「本场景认不认任务类型」，campus 场景必然返回 40001。
   * 那是探测的设计结果，不是用户操作的失败——弹全局错误会让每次进图谱页
   * 都出现一条红条，看起来像系统坏了。真实查询（点查询按钮）仍走非 silent，
   * 那才需要提示。 */
  graph: ({ centerType = 'STUDENT', centerId = '20210001', depth = 1, limit = 200, asOf = '', silent = false } = {}) =>
    request(
      { url: '/graph/graph', method: 'get', params: { centerType, centerId, depth, limit, ...(asOf ? { asOf } : {}) }, silent },
      () => mock.mockGraph(centerType, centerId, depth, asOf)
    ),
  // §4.2 学生图标签
  studentTags: (studentId) => request({ url: `/graph/student/${studentId}/tags`, method: 'get' }, () => mock.mockGraphTags()),
  // §4.3 课程影响力榜（来自 GraphX PageRank 结果）
  /* silent：这两个是图分析的辅助数据，失败属于正常状态而不是故障。
   * 算法没跑过时后端返回 60004「尚未执行 PageRank」——那是「还没算」，
   * 不是「算错了」。弹全局错误会让用户以为系统出问题，而正确表现是
   * 侧栏那两栏显示「暂无排行 / 暂无社群」。
   * 同理，切到未灌图的场景时也会 60004，那是场景状态，不是错误。 */
  courseRank: (top = 20) => request({ url: '/graph/rank/courses', method: 'get', params: { top }, silent: true }, () => mock.mockCourseRank(top)),
  // §4.4 社群分布（LPA 标签传播）
  communities: () => request({ url: '/graph/communities', method: 'get', silent: true }, () => mock.mockCommunities()),
  // §4.5 图推荐 · 课程
  recommendCourses: (studentId, top = 10) =>
    request({ url: '/graph/recommend/courses', method: 'get', params: { studentId, top } }, () => mock.mockRecommendCourses(top)),
  // §4.6 图推荐 · 社团
  recommendClubs: (studentId, top = 10) =>
    request({ url: '/graph/recommend/clubs', method: 'get', params: { studentId, top } }, () => mock.mockRecommendClubs(top)),
  // §4.7 内部同步接口（外部写入走 Kafka campus.graph.sync，前端不调用）
  sync: (payload) => service.post('/graph/sync', payload),
  // §4.10 供需双边匹配：两侧评分取较小值作为总分，理由逐条展示
  bilateralMatch: (taskId, top = 10) =>
    request(
      { url: '/graph/recommend/match', method: 'get', params: { taskId, top } },
      () => mock.mockBilateralMatch(taskId, top)
    ),
  // §4.12 接单者信誉：合成分用于排序展示，两个分项用于归因（项目负责人裁决 K-01 拆两分）
  reputationOne: (workerId) =>
    request(
      { url: `/graph/reputation/worker/${workerId}`, method: 'get' },
      () => mock.mockReputation(workerId)
    ),
  reputationRank: (top = 20) =>
    request({ url: '/graph/reputation/rank', method: 'get', params: { top } }, () => mock.mockReputationRank(top)),
  // §4.13 事件写入审计（只读）：与 §4.8 的 /graph/scene/audit（场景切换审计）不是一回事，
  // 后者记的是谁把哪个场景版本换成了哪个，这里记的是每条事件写图的结果
  eventAudit: (params) =>
    request({ url: '/graph/audit/events', method: 'get', params }, () => mock.mockEventAudit(params)),
  // 节点规模与按类型分布：byType 的键是图上的实体标签，用来标注下拉里哪些类型已有数据。
  /* 走普通通道而不是 /graph/admin/*：后者要 ADMIN 角色或内部令牌，
   * 学生/员工/医生打开图谱页时会 403，控制台留红字、下拉没有计数。
   * 这条只读、只给类型与计数，与 /graph/nodes 的边界一致。 */
  nodeCatalogStats: () =>
    request({ url: '/graph/node-catalog/stats', method: 'get', silent: true }),
  /* 按类型列节点（只读，走 JWT）：
   * 页面需要「图里一共有哪些项目/员工」，只按一个中心点取两跳子图会漏节点。
   * 与 /admin/node-catalog 的区别是鉴权通道——那条要内部令牌，浏览器拿不到。 */
  nodes: (params) =>
    request({ url: '/graph/nodes', method: 'get', params, silent: true })
}

// ============ 4x. 接单闭环写接口（§4.11 发布/接单/完成/评价）============
// 为什么不用 mock 工厂：这是写接口。降级到演示数据等于在界面上演一遍"发布成功了"，
// 而图上什么都没变——比报错更误导。失败就如实失败，让调用方看到真实结果。
export const orderApi = {
  publish: (data) => request({ url: '/graph/order/publish', method: 'post', data }),
  accept: (data) => request({ url: '/graph/order/accept', method: 'post', data }),
  complete: (data) => request({ url: '/graph/order/complete', method: 'post', data }),
  review: (data) => request({ url: '/graph/order/review', method: 'post', data }),
  cancel: (data) => request({ url: '/graph/order/cancel', method: 'post', data }),
  status: (taskId) => request({ url: `/graph/order/${taskId}/status`, method: 'get' })
}

// ============ 4x. 场景配置与隐私口径（§4.8）============
// 只读接口：切场景与改位置源属于运维操作（需内部令牌 / 改 runtime.json），前端不提供写入入口。
export const sceneApi = {
  current: () => request({ url: '/graph/scene/current', method: 'get' }, () => mock.mockSceneCurrent()),
  list: () => request({ url: '/graph/scene/list', method: 'get' }, () => mock.mockSceneList()),
  /* 场景模型快照：metrics/rules/terminology。
     entityTypes 字段当前不在后端快照里，图谱页下拉改由 sceneEntities 接口提供。 */
  model: (fields) => request({ url: '/graph/scene/model' + (fields ? '?fields=' + encodeURIComponent(fields) : ''), method: 'get' }),
  // 当前场景的实体类型清单随 /scene/current 下发，不另起接口：
  // 后端只维护一份配置出口，前端不必猜 /scene/model 支持哪些 fields。
  sceneEntityTypes: () => request({ url: '/graph/scene/current', method: 'get' }, () => mock.mockSceneCurrent()),
  /* 跨场景联合查询：同一套引擎在不同场景包下按共同实体（如学生）做联合检索。
     学生的数据范围是 SELF，会绕开按班级/院系的收敛，所以后端限定 ADMIN/TEACHER 可用。 */
  crossScene: (params) => request({ url: '/graph/cross-scene', method: 'get', params }),
  /* 切场景是运维动作：改的是线上生效的场景包，会让存量图节点的实体 key 失效。
     后端只认 X-Internal-Token，业务 ADMIN 也会被拒（30003），
     所以令牌由运维在页面上临时提供，只在这一次请求头里出现，不进存储、不进日志。 */
  switchScene: (params, token) =>
    request({
      url: '/graph/scene/switch',
      method: 'post',
      params,
      headers: token ? { 'X-Internal-Token': token } : {}
    })
}

// ============ 4x. 租户守卫 · 平台运维只读（/api/graph/admin/tenants/**）============
// 这三个接口在网关上是 internalOnly 规则：只认 X-Internal-Token，业务 ADMIN 角色也会被拒（30003）。
// 所以令牌不能像 JWT 那样常驻在拦截器里——它由运维在页面上临时提供，只在这一次请求头里出现，
// 不进浏览器存储、不进日志。走 request() 而不走 mock 工厂：这类数据一旦降级成演示值，
// 运维会拿假名单去核对生效结果，比直接报错更危险。
export const tenantsApi = {
  // 名单、熔断与配额快照
  // silent：令牌无效由页面自己的无权限态说明，不再叠一条 3 秒气泡（两处说同一件事，
  // 气泡消失后页面提示还在，读的人会以为状态变了）。
  guards: (internalToken) =>
    request({
      url: '/graph/admin/tenants/guards',
      method: 'get',
      headers: { 'X-Internal-Token': internalToken },
      silent: true
    }),
  // 单租户用量（§4.18）。withQuota=true 让运维一屏看到「用了多少 / 最多多少」，
  // 省掉第二轮请求：上限放在独立的 limits 段里，不与 used* 摊平，前缀不会混。
  // 不加 mock 工厂：用量一旦降级成演示数字，运维会拿它判断配额占用。
  usage: (internalToken, tenantId) =>
    request({
      url: '/graph/admin/tenants/' + encodeURIComponent(tenantId) + '/usage',
      method: 'get',
      params: { withQuota: true },
      headers: { 'X-Internal-Token': internalToken },
      silent: true
    }),
  // 跨租户图规模（/tenants/overview）不接：逐租户字段已改名 usedNodes/usedEdges 并改用
  // 按租户口径，但这一页要的是「单个租户用了多少 / 最多多少」，走上面的 usage 更直接；
  // 再接一遍 overview 只会让同一屏出现两套租户口径。
  // 单租户生效配额（/tenants/{tenantId}/quota）也不单独调：guards 的分租户 quota 与它同源
  // （都走 TenantProperties.quotaFor），用量接口的 limits 又给了一次上限，第三次请求没有新信息。
}

// ============ 5. realtime-service · :8085 ============
export const realtimeApi = {
  // §5.1 预警列表（COUNSELOR 强制本班）
  /* sceneId 只用来决定降级演示数据：企业/医院不能拿校园的学生预警冒充自己的业务对象。 */
  warnings: (params, sceneId) =>
    request(
      { url: '/realtime/warnings', method: 'get', params },
      () => mock.mockWarnings(params?.page, params?.size, params?.status, sceneId)
    ),
  // §5.2 预警详情（含 followUps）
  warningDetail: (id) => request({ url: `/realtime/warnings/${id}`, method: 'get' }, () => mock.mockWarningDetail(id)),
  // §5.3 预警跟进（PENDING → FOLLOWING，带 version 乐观锁）
  follow: (id, data) => request({ url: `/realtime/warnings/${id}/follow`, method: 'put', data }, () => ({ status: 'FOLLOWING', version: (data?.version || 1) + 1 })),
  // §5.4 预警关闭（→ CLOSED）
  close: (id, data) => request({ url: `/realtime/warnings/${id}/close`, method: 'put', data }, () => ({ status: 'CLOSED', version: (data?.version || 1) + 1 })),
  // §5.5 图书馆入馆实时（Flink TUMBLE 1h）
  libGate: (hours = 24) => request({ url: '/realtime/lib-gate', method: 'get', params: { hours } }, () => mock.mockLibGate(hours)),
  // §5.6 实时排行榜（Redis ZSET）
  rank: (type = 'course', top = 10) => request({ url: `/realtime/rank/${type}`, method: 'get', params: { top } }, () => mock.mockRealtimeRank(type, top)),
  // §5.7 预警规则管理（Flink 每 60s 拉取）
  getRules: () => request({ url: '/admin/realtime/rules', method: 'get' }, () => mock.mockRealtimeRules()),
  updateRules: (data) => service.put('/admin/realtime/rules', data),
  // §5.8 实时指标汇总
  metrics: () => request({ url: '/realtime/metrics', method: 'get' }, () => mock.mockRealtimeMetrics())
}

// ============ 6. ai-service · :8086（Q-K2 四层校验为安全红线）============
export const aiApi = {
  // §6.1 NL2SQL（maxRows 默认 200 / 上限 1000 硬截断）
  nl2sql: (question, maxRows = 200) =>
    request({ url: '/ai/nl2sql', method: 'post', data: { question, maxRows }, timeout: 30000 }, () => mock.mockNl2sql(question)),
  // §6.2 人才画像报告（disclaimer 必展示）
  portraitReport: (studentId) =>
    request({ url: `/ai/portrait/${studentId}`, method: 'post' }, () => mock.mockPortraitReport(studentId)),
  // §6.3 内容审核（static 敏感词 + 人工复核，只建议不阻断）
  moderate: (text, scene = 'SIGNATURE') =>
    request({ url: '/ai/moderate', method: 'post', data: { text, scene } }, () => mock.mockModerate(text)),
  // §6.4 校园活跃度周报（ADMIN）
  weeklyReport: (data) => request({ url: '/ai/weekly-report', method: 'post', data }, () => null),
  // §6.5 模型状态（ADMIN，含降级与显存）
  status: () => request({ url: '/ai/status', method: 'get' }, () => mock.mockModelStatus())
}

// ============ 7. notification-service · :8087（唯一 WebSocket 持有者）============
/**
 * 图算法：先跑再查。
 *
 * 榜单与社群接口在算法未跑时返回 60004「图数据未就绪」——
 * 这是刻意的：没算过的排名不该假装有结果。
 * 所以页面上的「算一下」必须分两步：先触发算法，再取榜单。
 */
export const algoApi = {
  // 路径是 /graph/algo/*，不是 /graph/*：AlgoController 的类级映射带 algo 前缀
  pagerank: () => request({ url: '/graph/algo/pagerank', method: 'post', silent: true }),
  lpa: () => request({ url: '/graph/algo/lpa', method: 'post', silent: true }),
  communities: () => request({ url: '/graph/communities', method: 'get', silent: true }),
  courseRank: (top = 8) => request({ url: '/graph/rank/courses', method: 'get', params: { top }, silent: true }),
}

/** 实时地图用的轨迹点。source 为 real/demo，前端据此标注数据性质。 */
export const positionApi = {
  trajectory: (params) => request({ url: '/graph/scene/position-source/trajectory', method: 'get', params }),
  status: () => request({ url: '/graph/scene/position-source/status', method: 'get' }),
  probe: () => request({ url: '/graph/scene/position-source/probe', method: 'get' }),
  /** 一张跑腿单的配送路径。source=derived 表示按订单状态推算，不是真实 GPS。 */
  orderRoute: (params) => request({ url: '/graph/scene/position-source/order-route', method: 'get', params }),
}

export const notifyApi = {
  // §7.2 消息列表
  messages: (params) => request({ url: '/notify/messages', method: 'get', params }, () => mock.mockMessages()),
  // §7.3 未读数（Redis Hash）
  unread: () => request({ url: '/notify/unread-count', method: 'get' }, () => mock.mockUnread()),
  // §7.4 标记已读
  read: (msgId) => request({ url: `/notify/messages/${msgId}/read`, method: 'put' }, () => ({ unreadTotal: 4 })),
  // §7.5 全部已读
  readAll: (msgType) => request({ url: '/notify/messages/read-all', method: 'put', data: { msgType } }, () => ({ unreadTotal: 0 })),
  // §7.6 发送通知（ADMIN/内部）
  send: (data) => service.post('/notify/send', data),
  // §7.7 模板管理
  templates: () => service.get('/admin/notify/templates'),
  updateTemplates: (data) => service.put('/admin/notify/templates', data),

  /* 好友通讯录（/notify/friends）。单独成组而不是并进 dmApi：
   * 通知是「系统告诉某人」，私信是「两人说了什么」，好友是「能不能找到这个人」，
   * 三个对象不同。混进 dmApi 会让「删好友」读起来像删聊天记录。
   * 列表与搜索挂 silent：失败态由消息页自己给出「通讯录暂时打不开」，
   * 再叠一条 3 秒气泡说的是同一件事，且气泡消失后页面提示还在，读者会以为状态变了。 */
  friendList: () => request({ url: '/notify/friends', method: 'get', silent: true }),
  searchFriends: (keyword) =>
    request({ url: '/notify/friends/search', method: 'get', params: { keyword }, silent: true }),
  // 加好友是双向且幂等的：重复调用不会多出一条关系，页面不必先查再写
  addFriend: (friendId) => request({ url: '/notify/friends', method: 'post', data: { friendId } }),
  // 删好友同样双向；后端对「本来就不是好友」返回 removed=false，按成功处理
  removeFriend: (friendId) => request({ url: `/notify/friends/${friendId}`, method: 'delete' })
}

/* 站内消息（点对点私信）。与上面的 notifyApi 分开：
 * 那个是「系统发给某人」的单向通知，按接收者分页；这个是两人往返的对话，按对端分页。
 * 合并会让两边的未读口径互相干扰——标记预警已读时顺手清掉私信未读。
 * 身份与场景由网关从令牌与账号注入，前端只传对端 ID，不自己拼发送者。 */
export const dmApi = {
  // 发一条私信；delivered=false 表示对端不在线，消息已落库，上线后仍能看到
  send: (data) => request({ url: '/notify/dm', method: 'post', data }),
  // 与某人的往返对话：后端按时间倒序给，页面负责翻成聊天顺序
  conversation: (peerId, page = 1, size = 50) =>
    request({ url: '/notify/dm', method: 'get', params: { peerId, page, size } }),
  // 会话列表：每个对端最后一条 + 未读数
  conversations: () => request({ url: '/notify/dm/conversations', method: 'get' }),
  // 打开对话即标记已读，否则未读角标会停在旧数字，用户以为还有新消息
  read: (peerId) => request({ url: '/notify/dm/read', method: 'post', params: { peerId } }),
  // 页面头部的总未读数
  unread: () => request({ url: '/notify/dm/unread', method: 'get' })
}

// ============ 8. file-service · :8088 ============
export const fileApi = {
  // §8.1 上传（≤10MB，白名单，图片自动压缩+缩略图）
  upload: (file, bizType = 'AVATAR', bizId) => {
    const form = new FormData()
    form.append('file', file)
    form.append('bizType', bizType)
    if (bizId) form.append('bizId', bizId)
    return service.post('/files/upload', form, { headers: { 'Content-Type': 'multipart/form-data' } })
  },
  // §8.2 签名 URL（默认 3600s，上限 86400）
  url: (fileId, expiresIn = 3600) => request({ url: `/files/${fileId}/url`, method: 'get', params: { expiresIn } }, () => ({ url: '', expiresIn })),
  // §8.3 删除
  remove: (fileId) => service.delete(`/files/${fileId}`),
  // §8.4 配额
  quota: () => request({ url: '/files/quota', method: 'get' }, () => ({ usedBytes: 10485760, limitBytes: 209715200, fileCount: 12 }))
}

// ============ 9. analytics-service · :8089 ============
export const analyticsApi = {
  // §9.1 大屏总览（一次拉全屏，P95 ≤2s：后端并行 Feign + Redis 60s）
  screenOverview: () => request({ url: '/analytics/screen/overview', method: 'get' }, () => mock.mockScreenOverview()),
  // §9.2 专项统计
  stats: (metric, params) =>
    request({ url: `/analytics/stats/${metric}`, method: 'get', params }, () => mock.mockStat(metric, params?.from, params?.to)),
  // §9.3 导出（>5 万行强制异步）
  export: (data) => request({ url: '/analytics/export', method: 'post', data }, () => ({ taskId: 'exp-demo', status: 'SUCCESS', rowCount: 2000 })),
  // §9.4 导出任务查询
  exportStatus: (taskId) => request({ url: `/analytics/export/${taskId}`, method: 'get' }, () => ({ taskId, status: 'SUCCESS' })),
  /* §9.5 指标异动归因（「为什么变」）：只读拆解，status 可能是 ok / no-data / unavailable。
   * 不挂演示数据工厂：归因结论会被当依据用，降级成演示数字就成了假原因，
   * 比明确报错更容易误导。silent：抽屉内自己承载错误态与重试，不再叠一条 3 秒气泡。 */
  attributionWarnings: (params) =>
    request({ url: '/analytics/attribution/warnings', method: 'get', params, silent: true })
}

/* 问题驱动找人：「谁能帮我」页专用。
 * 单独成组而不是并入 graphApi：那一组是图谱探索与算法，语义是「看图」，
 * 这个是按一句话检索人；混在一起以后按分组找接口会找错地方。 */
export const whoApi = {
  whoCanHelp: (q, limit = 3) => request({ url: '/graph/who-can-help', method: 'get', params: { q, limit } }),
}

export default {
  auth: authApi,
  user: userApi,
  data: dataApi,
  graph: graphApi,
  realtime: realtimeApi,
  ai: aiApi,
  notify: notifyApi,
  dm: dmApi,
  file: fileApi,
  analytics: analyticsApi,
  who: whoApi
}
