// 与 docs/API契约.md §0.5 错误码总表逐条对应，前端统一处理
export const CODE = {
  OK: 0,
  PARAM_INVALID: 10001,
  BODY_PARSE: 10002,
  PAGE_INVALID: 10003,
  UNAUTHORIZED: 20001,
  TOKEN_EXPIRED: 20002,
  TOKEN_REVOKED: 20003,
  ACCOUNT_LOCKED: 20004,
  ACCOUNT_DISABLED: 20005,
  BAD_CREDENTIAL: 20006,
  ROLE_DENIED: 30001,
  SCOPE_DENIED: 30002,
  // 30003 是「入口不对」而不是「角色不够」：内部端点只认平台运维令牌，业务 ADMIN 也拒。
  // 与 30001 分开命名，页面才能给出「换个通道」而不是「换个角色再来」的提示。
  INTERNAL_TOKEN_INVALID: 30003,
  ACCOUNT_EXISTS: 40001,
  // 40001 是通用业务码：注册时表示学号重复；图查询里表示 centerType 不在当前场景的类型目录（契约 §4.1）。
  // 消息里由后端带上可选类型清单，前端照原文展示，不要套用「学号已存在」的文案。
  TYPE_NOT_IN_CATALOG: 40001,
  STUDENT_NOT_FOUND: 40002,
  COURSE_NOT_FOUND: 40003,
  WARNING_NOT_FOUND: 40004,
  STATE_ILLEGAL: 40005,
  QUOTA_EXCEEDED: 40006,
  FILE_TYPE_UNSUPPORTED: 40007,
  FILE_TOO_LARGE: 40008,
  EXPORT_BUSY: 40009,
  /* 两个内部错误码并存，来源不同，页面要同时认：
   *   50000 = graph-service 的 INTERNAL_ERROR（GlobalExceptionHandler 未捕获异常）
   *   99999 = realtime-service 的 INTERNAL（同一个语义，码值不同）
   * 只判一个的话另一侧会落到兜底，用户看到「服务内部错误（50000）」这种原文。 */
  INTERNAL_ERROR: 50000,
  REALTIME_INTERNAL: 99999,
  DOWNSTREAM_UNAVAILABLE: 50001,
  RATE_LIMITED: 50002,
  CIRCUIT_OPEN: 50003,
  TIMEOUT: 50004,
  AI_UNAVAILABLE: 60001,
  SQL_REJECTED: 60002,
  AI_TIMEOUT: 60003,
  PORTRAIT_NOT_READY: 60004
}

// 产品名集中一处，登录页、大屏标题与浏览器标题共用
// 场景包切换时这里换成对应产品名，其余代码不动
export const PRODUCT_NAME = '个人关系智能引擎'

// 错误码分段提示（§0.5：1xxxx 参数 / 2xxxx 认证 / 3xxxx 权限 / 4xxxx 业务 / 5xxxx 治理 / 6xxxx AI）
export const CODE_SECTION = {
  1: '请求参数有误，请检查后重试',
  2: '登录状态异常，请重新登录',
  3: '当前账号无权访问该资源',
  4: '业务处理失败',
  5: '后端服务暂不可用，请稍后再试',
  6: 'AI 服务暂不可用'
}
export function sectionHint(code) {
  const n = Number(code)
  if (!Number.isFinite(n) || n === 0) return ''
  return CODE_SECTION[Math.floor(n / 10000)] || '请求失败'
}

// ADR-06 数据范围（后端 L3 强制；前端只用它做入口可见性，不作安全依据）
export const SCOPE = { ALL: 'ALL', COLLEGE: 'COLLEGE', CLASS: 'CLASS', SELF: 'SELF' }
/* 六个角色码。EMPLOYEE / DOCTOR 是三场景改造时新增的：企业员工与医护共用
 * STUDENT 那套账号体系，但角色码不同。这两个码原先没进常量表，
 * 结果是路由 roles 白名单里写不出来，企业/医院账号点开行业视图一律 403——
 * 页面在菜单里能看见，点进去说「无权访问」。 */
export const ROLE = {
  STUDENT: 'STUDENT',
  TEACHER: 'TEACHER',
  COUNSELOR: 'COUNSELOR',
  ADMIN: 'ADMIN',
  EMPLOYEE: 'EMPLOYEE',
  DOCTOR: 'DOCTOR'
}

// 项目负责人裁决 Q-J：预警状态机 PENDING → FOLLOWING → CLOSED
export const WARNING_STATUS = {
  PENDING: { label: '待处理', type: 'danger' },
  FOLLOWING: { label: '跟进中', type: 'warning' },
  CLOSED: { label: '已关闭', type: 'success' }
}
export const LEVEL_TYPE = { HIGH: 'danger', MEDIUM: 'warning', LOW: 'info' }
export const ACTIVITY_LABEL = {
  VERY_HIGH: '极高活跃',
  HIGH: '高活跃',
  MEDIUM: '中活跃',
  LOW: '低活跃'
}

// 节点类型色表：3D 星图与二维界面的唯一取色来源（设计规范 §6.3）。
// 深色底上按此调亮度；二维界面引用同一组值，保证星图与 UI 属于同一个产品。
export const GRAPH_COLORS = {
  Student: '#8fd8ff',
  Course: '#4ade9c',
  Club: '#f2b04a',
  Teacher: '#f27d6a',
  Dept: '#b48cff',
  Dorm: '#9aa5b5'
}

// 未知类型与图例兜底：颜色只能从色表取，脚本里不允许再出现字面色值
export const GRAPH_FALLBACK_COLOR = GRAPH_COLORS.Dorm

/* 按场景实体清单生成节点类型色表。
 *
 * 静态六类只覆盖校园域，企业/医院场景的 Employee、Department、Project、Patient、Doctor
 * 在静态表里查不到，全部落到同一个兜底色，星图"按类型辨色"就失效了。
 *
 * 取色规则：色相只从上面六个既有值里按序循环取，超出六类时复用，不新造色。
 * 循环复用会带来同色，但类型顺序是场景配置里的稳定顺序，同色只在第 7 类以后出现，
 * 而环带分区（layout 的 typeRank）仍然按类型逐一分开，两组视觉能力不会同时失效。
 */
export function graphTypeColors(types) {
  const palette = Object.values(GRAPH_COLORS)
  const out = { ...GRAPH_COLORS }
  for (const [i, t] of (Array.isArray(types) ? types : []).entries()) {
    const label = String(t ?? '').trim()
    if (label && !(label in out)) out[label] = palette[i % palette.length]
  }
  return out
}

// 星图尘埃两层基色：外圈偏蓝、内圈偏白，场景在两者之间按随机权重插值。
// 尘埃是氛围层但同样属于星图取色范围，色值只能落在这里（§6.3 色表唯一落点）。
export const GRAPH_DUST_COLORS = {
  outer: '#9fc6ff',
  inner: '#e6f0ff'
}

// 图表统一注入色：禁彩虹系列色，主序列走强调色，对比序列走语义绿
export const CHART_COLOR = {
  primary: '#0b7285',
  contrast: '#2f9e6e',
  danger: '#b5432f',
  warn: '#b7791f',
  grid: '#e2e5e9',
  axis: '#6b7280',
  // 第四序列与饼图描边：都从既有色板取，不新造色
  neutral: '#5f6b7a',
  surface: '#ffffff',
  /* 深色域主序列：从光青改紫罗兰。
   * 依据用户选定的 wope 参考图——深色底上主色是紫色系，青色在紫底上会「发绿」。
   * 亮度实测：在 #080018 上 8.9:1，在 #241f44 上 6.4:1，都过 AA。 */
  darkPrimary: '#a78bfa',
  darkContrast: '#34d399',
  /* 网格与轴线跟随紫调底，不用原来的蓝灰 */
  darkGrid: '#1a1636',
  darkAxis: '#6b6580',
  darkPanel: '#0c0a1e',
  /* 热力图色阶：紫调单色由深到亮，不用彩虹系列。
   * 中间三档在紫底上保持可辨差异，最亮一档与 darkPrimary 同色系。 */
  /* 深色大屏热力图：紫调由深到亮 */
  darkScale: ['#12102a', '#241f44', '#4c3a8a', '#7c63c8', '#a78bfa'],
  /* 浅色大屏热力图：同一色相但整体提亮。
   * 深色色阶直接放到浅底上会「糊成一块深紫」——最深两档在 #f3f5f7 上
   * 对比度只有 1.2 左右，读者分不出格子。浅底要从浅到深反向排。 */
  /* 浅色大屏热力图：中性灰阶，不用紫色。
   * 依据浅色参考图（Formable / PearsDB）：浅色模式的语言是「中性 + 墨黑」，
   * 紫色是 wope 深色图的语言。浅底上放紫色色阶会显得突兀。
   * 灰阶在浅底上按亮度区分，深浅差异比彩色更清楚。 */
  lightScale: ['#f3f5f7', '#dfe3e8', '#b8bfc7', '#7d8794', '#14161a'],

  /* ===== 浅色大屏专用（screen-*）=====
   * 浅色参考图（Formable / PearsDB）的语言是「中性 + 墨黑 + 一点绿」，
   * 不是紫色。浅色大屏必须用这一套，不能复用 dark* 系列——
   * 之前大屏图表全写死 darkPrimary，切浅色后浅底配紫线，
   * 这就是「改了还是紫色」的真正原因。 */
  screenLightPrimary: '#14161a',
  screenLightContrast: '#15803d',
  screenLightGrid: '#e2e5e9',
  screenLightAxis: '#666d7a',
  screenLightPanel: '#ffffff'
}

/**
 * 地图标记色。按设备轮换，让同一台设备的移动点在图上连成可辨的轨迹。
 *
 * 只放 6 个：再多就没有一眼可分辨的差异，颜色会退化成一堆相似的点。
 * 色值取自产品既有色系（星图节点色 + 图表语义色），不新造色相。
 *
 * 必须声明在 CHART_COLOR / GRAPH_COLORS 之后——ESM 的 const 有暂时性死区，
 * 提前引用会抛 "Cannot access before initialization"，而且这个错误发生在
 * 模块求值期，整个前端白屏，页面上连登录框都渲染不出来。
 */
export const MAP_MARKER_COLORS = [
  CHART_COLOR.primary,
  CHART_COLOR.contrast,
  CHART_COLOR.warn,
  GRAPH_COLORS.Dept,
  CHART_COLOR.danger,
  GRAPH_COLORS.Student
]

// 展示口径：批处理结果 / 实时数据
export const DATA_FRESHNESS = {
  BATCH: { label: '批处理' },
  REALTIME: { label: '实时' }
}
