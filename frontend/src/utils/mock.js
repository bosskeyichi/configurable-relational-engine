// 演示数据兜底（项目负责人裁决 Q-B：纯模拟 + 固定随机种子 seed=20260101）
// 用途：VITE_DATA_MODE=auto/mock 时，后端未启动也能完整演示三大模块。
// 所有字段严格按 docs/API契约.md 出参形状构造，不含任何真实个人信息。
import dayjs from 'dayjs'

// —— 固定种子 LCG（可复现，演示两次演示数据一致）——
let seed = 20260101
function rnd() {
  seed = (seed * 1103515245 + 12345) % 2147483648
  return seed / 2147483648
}
function resetSeed() {
  seed = 20260101
}
function pick(arr) {
  return arr[Math.floor(rnd() * arr.length)]
}
function int(min, max) {
  return Math.floor(rnd() * (max - min + 1)) + min
}

const DEPTS = ['计算机学院', '数学学院', '外国语学院', '经济管理学院', '机械工程学院', '艺术设计学院', '物理学院', '材料学院']
const SURNAMES = ['张', '李', '王', '刘', '陈', '杨', '赵', '黄', '周', '吴', '徐', '孙', '马', '朱', '胡']
const GIVEN = ['伟', '芳', '娜', '敏', '静', '磊', '洋', '勇', '艳', '杰', '涛', '明', '超', '秀英', '霞']
const COURSES = ['高等数学', '线性代数', '数据结构', '操作系统', '计算机网络', '机器学习', '数据库原理', '软件工程', '编译原理', '概率论']
const CLUBS = ['科技创新协会', '青年志愿者协会', '篮球社', '摄影社', '辩论社', '吉他社', '机器人社']
const TAGS = ['计算机/编程', '科幻小说', '科技创新', '文学/散文', '体育运动', '音乐', '社会实践']
const COMMUNITY = ['考研党', '竞赛党', '社交达人', '沉默型']

function name() {
  return pick(SURNAMES) + pick(GIVEN)
}
function now() {
  return dayjs().format('YYYY-MM-DD HH:mm:ss')
}
function hoursAgo(h) {
  return dayjs().subtract(h, 'hour').format('YYYY-MM-DD HH:mm:ss')
}

// ============ auth-service ============
/* 演示态账号口径与后端种子一致：三业务域各一个普通账号，场景靠 sceneId 区分。
 * 口令不写进前端：真实链路走后端；演示态只校验账号存在，口令由后端按环境变量注入。 */
const USERS = {
  student: { userId: 20210001, account: '20210001', name: '张三', roles: ['STUDENT'], scope: 'SELF', sceneId: 'campus' },
  employee: { userId: 1001, account: '1001', name: '陈立', roles: ['STUDENT'], scope: 'SELF', sceneId: 'enterprise' },
  doctor: { userId: 7001, account: '7001', name: '林医生', roles: ['STUDENT'], scope: 'SELF', sceneId: 'hospital' },
  teacher: { userId: 10001, account: '10001', name: '李老师', roles: ['TEACHER'], scope: 'COLLEGE:1', sceneId: 'campus' },
  counselor: { userId: 20001, account: '20001', name: '王辅导员', roles: ['COUNSELOR'], scope: 'CLASS:301', sceneId: 'campus' },
  admin: { userId: 1, account: 'admin', name: '系统管理员', roles: ['ADMIN'], scope: 'ALL', sceneId: null }
}

const PERMISSIONS = {
  STUDENT: ['user:profile:read', 'user:portrait:self', 'ai:nl2sql:use', 'graph:recommend:read', 'notify:read'],
  TEACHER: ['user:profile:read', 'user:student:list', 'data:overview', 'graph:graph:read', 'ai:nl2sql:use', 'analytics:screen'],
  COUNSELOR: ['user:profile:read', 'user:student:list', 'user:warning:follow', 'realtime:warning:list', 'graph:graph:read'],
  ADMIN: [
    'user:profile:read', 'user:student:list', 'user:warning:follow', 'auth:user:list',
    'data:overview', 'data:job:trigger', 'graph:graph:read', 'realtime:warning:list',
    'ai:nl2sql:use', 'ai:report:weekly', 'analytics:screen', 'analytics:export', 'notify:admin'
  ]
}

export const mockLogin = ({ account, password }) => {
  resetSeed()
  const hit = Object.values(USERS).find((u) => u.account === account)
  /* 演示态不含口令：只校验账号存在且用户填了非空口令，
   * 真实口令由后端按环境变量注入并校验，前端不复制一份。 */
  if (!hit || !password) {
    const err = new Error('账号或密码错误')
    err.code = 20006
    err.userMessage = '账号或密码错误（20006）'
    throw err
  }
  const user = { ...hit }
  return {
    token: 'mock.jwt.' + btoa(JSON.stringify({ uid: hit.userId, exp: Date.now() + 7200000 })),
    refreshToken: 'mock.refresh.' + hit.userId,
    tokenType: 'Bearer',
    expiresIn: 7200,
    user
  }
}

export const mockPermissions = (user) => {
  const roles = user?.roles || ['STUDENT']
  return {
    userId: user?.userId || 20210001,
    roles,
    scope: user?.scope || 'SELF',
    permissions: PERMISSIONS[roles[0]] || PERMISSIONS.STUDENT,
    menus: [
      { code: 'screen', name: '数据大屏', allowed: true },
      { code: 'student', name: '学生端', allowed: true },
      { code: 'admin', name: '管理后台', allowed: roles.includes('ADMIN') || roles.includes('TEACHER') || roles.includes('COUNSELOR') },
      { code: 'graph', name: '知识图谱', allowed: true },
      { code: 'ai', name: 'AI 助手', allowed: true }
    ]
  }
}

// ============ user-service ============
// 本人资料按当前登录角色返回：管理员/教师/辅导员没有学号。
// 之前无论谁登录都回 studentId 20210001，演示态下管理员会看到「张三的画像」——
// 那不是他的画像，是另一个学生的，比空着更容易误导。
function currentRole() {
  try {
    const u = JSON.parse(localStorage.getItem('campus.user') || 'null')
    return u?.roles?.[0] || 'STUDENT'
  } catch {
    return 'STUDENT'
  }
}

/* 演示态下的企业员工 / 医院医护档案。
 *
 * 为什么不能沿用非学生分支的空白返回：那两个分支给的是 studentId=null、deptName=''，
 * 档案页与排班页只能显示「员工标识未提供」，看起来像页面坏了。
 * 这里的字段与场景属性字典同名，页面按同一口径读取。 */
const DEMO_STAFF = {
  enterprise: {
    employeeId: '1001',
    name: '陈立',
    deptName: '研发一部',
    roleName: '技术负责人',
    tenureMonths: 42,
    projectCount: 3,
    collabCount: 12,
    performanceScore: 88.5,
    skills: ['关系建模', '图查询优化', '团队协作'],
    collaborators: ['周敏', '李航']
  },
  hospital: {
    doctorId: '7001',
    name: '医生 7001',
    department: '心内科',
    shiftName: '白班',
    weeklyShifts: 5,
    dutyCount: 6,
    dutyHours: 48,
    caseCount: 128,
    avgSatisfaction: 4.6
  }
}

export const mockProfile = () => {
  const role = currentRole()
  const scene = demoSceneId
  if (DEMO_STAFF[scene]) {
    return { ...DEMO_STAFF[scene], roles: [role] }
  }
  if (role !== 'STUDENT') {
    const u = (() => {
      try {
        return JSON.parse(localStorage.getItem('campus.user') || 'null')
      } catch {
        return null
      }
    })()
    return {
      studentId: null,
      name: u?.name || '当前账号',
      deptName: '',
      majorName: '',
      grade: '',
      className: '',
      avatarUrl: '',
      roles: [role]
    }
  }
  return {
  studentId: 20210001,
  name: '张三',
  gender: 1,
  deptName: '计算机学院',
  majorName: '软件工程',
  grade: 2021,
  className: '软工 2101',
  phone: '138****0000',
  email: 'z***@edu.cn',
  avatarUrl: '',
  signature: '好好学习，天天向上'
  }
}

export const mockPortrait = (sid) => ({
  studentId: Number(sid) || 20210001,
  name: '张三',
  deptName: '计算机学院',
  className: '软工 2101',
  activityLevel: 'HIGH',
  potentialScore: 78.4,
  components: { score: 82.0, borrow: 66.7, courseBreadth: 50.0, club: 80.0, honor: 60.0 },
  interestTags: ['计算机/编程', '科幻小说', '科技创新'],
  communityLabel: '考研党',
  metrics: { gpa: 3.42, failCourseCount: 1, consumeAvg30d: '23.50', borrowCount90d: 8 },
  dataAsOf: dayjs().subtract(1, 'day').format('YYYY-MM-DD') + ' 02:15:00',
  algoVersion: 'v1'
})

export const mockTags = () => [
  { tagCode: 'BOOKWORM', tagName: '书虫型', weight: 0.8231 },
  { tagCode: 'EXAM_ORIENTED', tagName: '考研型', weight: 0.7654 },
  { tagCode: 'INNOVATOR', tagName: '创新实践型', weight: 0.6212 },
  { tagCode: 'QUIET', tagName: '沉默型', weight: 0.3345 }
]

export const mockClassmates = (limit = 10) => {
  resetSeed()
  return Array.from({ length: Math.min(limit, 10) }, (_, i) => ({
    studentId: 20210002 + i,
    name: name(),
    reason: pick(['同寝室', '同社团', '共同课程 3 门', '同班级']),
    similarity: Number((0.9 - i * 0.05).toFixed(2))
  }))
}

export const mockStudents = (page = 1, size = 20, filters = {}) => {
  resetSeed()
  const total = 20000
  const records = Array.from({ length: size }, (_, i) => {
    const idx = (page - 1) * size + i
    const potential = Number((100 - rnd() * 45).toFixed(2))
    return {
      studentId: 20210001 + idx,
      name: name(),
      deptName: filters.deptName || pick(DEPTS),
      className: '软工 21' + String((idx % 6) + 1).padStart(2, '0'),
      activityLevel: potential > 78 ? 'HIGH' : potential > 60 ? 'MEDIUM' : 'LOW',
      potentialScore: potential,
      failCourseCount: int(0, 3),
      dataAsOf: dayjs().subtract(1, 'day').format('YYYY-MM-DD') + ' 02:15:00'
    }
  })
  return { records, total, page, size, pages: Math.ceil(total / size) }
}

// 账号列表与「学生列表」字段不同：账号、角色、数据范围、启用状态是 RBAC 视角的字段，
// 直接复用 mockStudents 会让角色/状态/范围三列全空——表格看起来像坏了，实际是数据形状不对。
export const mockAdminUsers = (page = 1, size = 20, filters = {}) => {
  resetSeed()
  const total = 48
  const ROLES = ['STUDENT', 'TEACHER', 'COUNSELOR', 'ADMIN']
  const SCOPES = { STUDENT: 'SELF', TEACHER: 'COLLEGE', COUNSELOR: 'CLASS', ADMIN: 'ALL' }
  const records = Array.from({ length: Math.min(size, total) }, (_, i) => {
    const idx = (page - 1) * size + i
    const roleCode = filters.roleCode || (idx % 12 === 0 ? 'ADMIN' : idx % 5 === 0 ? 'COUNSELOR' : idx % 3 === 0 ? 'TEACHER' : 'STUDENT')
    const status = filters.status === undefined || filters.status === '' ? (idx % 11 === 0 ? 0 : 1) : Number(filters.status)
    return {
      userId: 10000 + idx,
      account: roleCode === 'STUDENT' ? String(20210001 + idx) : String(10001 + idx),
      name: name(),
      roleCode,
      scopeType: SCOPES[roleCode],
      scopeValue: roleCode === 'ADMIN' ? '' : roleCode === 'STUDENT' ? '' : String((idx % 8) + 1),
      status,
      lastLoginAt: hoursAgo(int(1, 72))
    }
  })
  return { records, total, page, size, pages: Math.ceil(total / size) }
}

export const mockWeights = () => ({
  source: 'nacos',
  configKey: 'campus.portrait.weights',
  version: 'v1',
  potential: { score: 0.4, borrow: 0.2, courseBreadth: 0.2, club: 0.1, honor: 0.1 },
  activity: { login: 0.3, consume: 0.25, borrow: 0.25, libGate: 0.2 },
  thresholds: { veryHigh: 0.8, high: 0.6, medium: 0.4, low: 0.2 },
  appliedAt: dayjs().subtract(3, 'hour').format('YYYY-MM-DD HH:mm:ss')
})

// ============ data-service ============
export const mockDataOverview = () => ({
  studentTotal: 20000,
  courseTotal: 3000,
  teacherTotal: 800,
  clubTotal: 300,
  odsRowCounts: { ods_consume: 1200000, ods_borrow: 1000000, ods_score: 1500000, ods_lib_gate: 900000 },
  hudiTables: [
    { table: 'ods_consume', rows: 1200000, lastCommit: hoursAgo(0.5), lagSeconds: 38 },
    { table: 'ods_borrow', rows: 1000000, lastCommit: hoursAgo(0.6), lagSeconds: 42 },
    { table: 'ods_score', rows: 1500000, lastCommit: hoursAgo(1.2), lagSeconds: 55 },
    { table: 'ods_lib_gate', rows: 900000, lastCommit: hoursAgo(0.4), lagSeconds: 31 }
  ],
  dataAsOf: hoursAgo(0)
})

export const mockJobs = () => ({
  records: [
    // 作业名与 data-service 的 lake.trigger.commands 键保持一致：演示数据用别的名字，
    // 照着列表去触发会对不上，反而掩盖了真实接口的命名口径。
    { jobId: 'PortraitBatchJob-20261122', jobName: 'PortraitBatchJob', jobType: 'SPARK', status: 'SUCCESS', startAt: hoursAgo(20), endAt: hoursAgo(19.4), durationMs: 2160000, inputRows: 5600000, outputRows: 20000, error: null },
    { jobId: 'warning-detect-1', jobName: 'warning-detect', jobType: 'FLINK', status: 'RUNNING', startAt: hoursAgo(8), endAt: null, durationMs: null, inputRows: 120000, outputRows: 37, error: null },
    { jobId: 'hudi-compact-1', jobName: 'hudi-compact', jobType: 'SPARK', status: 'SUCCESS', startAt: hoursAgo(30), endAt: hoursAgo(29.5), durationMs: 1800000, inputRows: 400000, outputRows: 400000, error: null }
  ],
  total: 3, page: 1, size: 20, pages: 1
})

export const mockQuality = (bizDate) => ({
  bizDate: bizDate || dayjs().subtract(1, 'day').format('YYYY-MM-DD'),
  passCount: 8,
  failCount: 0,
  checks: [
    { code: 'DQ-01', name: '学生总数=20000', passed: true, actual: 20000 },
    { code: 'DQ-02', name: '消费金额非负', passed: true, actual: 'min=0' },
    { code: 'DQ-03', name: '学号外键完整率', passed: true, actual: '100%' },
    { code: 'DQ-04', name: '成绩区间[0,100]', passed: true, actual: 'min=0,max=100' },
    { code: 'DQ-05', name: '借阅日期不晚于今日', passed: true, actual: 'ok' },
    { code: 'DQ-06', name: '课程名非空', passed: true, actual: 'ok' },
    { code: 'DQ-07', name: '入馆记录无重复', passed: true, actual: '0 dup' },
    { code: 'DQ-08', name: '画像表与 ODS 行数一致', passed: true, actual: 20000 }
  ]
})

// ============ graph-service ============
/* 企业员工 / 医院医生的演示子图。
 *
 * 为什么要单独一支：档案页与排班页读的是中心节点的业务属性，
 * 而校园那支只给学院与 pagerank。企业/医院场景走到这里会拿到「员工 张三、
 * 所属学院 计算机学院」——称谓与字段都不对，页面上的部门、岗位、司龄全是空的。 */
const ORG_PEOPLE = [
  { id: '1001', name: '陈立', dept: '研发一部', role: '技术负责人', tenure: 42, projects: 3, collab: 12, perf: 88.5 },
  { id: '1002', name: '周敏', dept: '研发一部', role: '后端工程师', tenure: 8, projects: 2, collab: 5, perf: 62 },
  { id: '1003', name: '李航', dept: '数据平台部', role: '技术负责人', tenure: 60, projects: 4, collab: 21, perf: 92 }
]
const MEDIC_PEOPLE = [
  { id: '7001', name: '医生 7001', dept: '心内科', shift: '白班', cases: 128, duty: 6, hours: 48, satisfaction: 4.6 },
  { id: '7002', name: '医生 7002', dept: '呼吸科', shift: '夜班', cases: 96, duty: 9, hours: 72, satisfaction: 4.2 }
]

function mockPeopleGraph(kind, centerId, depth) {
  const people = kind === 'employee' ? ORG_PEOPLE : MEDIC_PEOPLE
  const center = people.find((p) => p.id === String(centerId)) || people[0]
  const label = kind === 'employee' ? 'Employee' : 'Doctor'
  const props = kind === 'employee'
    ? { employeeId: center.id, deptName: center.dept, roleName: center.role, tenureMonths: center.tenure, projectCount: center.projects, collabCount: center.collab, performanceScore: center.perf }
    : { doctorId: center.id, department: center.dept, shiftName: center.shift, caseCount: center.cases, dutyCount: center.duty, dutyHours: center.hours, avgSatisfaction: center.satisfaction }
  const nodes = [{ id: label + ':' + center.id, label, name: center.name, props }]
  const edges = []
  if (Number(depth) >= 1) {
    people.filter((p) => p.id !== center.id).forEach((p, i) => {
      const peerId = label + ':' + p.id
      nodes.push({ id: peerId, label, name: p.name, props: kind === 'employee' ? { employeeId: p.id, deptName: p.dept } : { doctorId: p.id, department: p.dept } })
      edges.push({ id: 'E:peer' + i, source: label + ':' + center.id, target: peerId, type: kind === 'employee' ? 'COLLABORATES' : 'COLLAB_DOCTOR', props: { weight: 0.6 } })
    })
  }
  return { nodes, edges, stats: { nodeCount: nodes.length, edgeCount: edges.length, truncated: false, asOfApplied: false } }
}

export const mockGraph = (centerType = 'STUDENT', centerId = '20210001', depth = 1, asOf = '') => {
  // 服务派单场景：从任务或接单者看出去，才看得到 ACCEPTS 边与带信誉的接单者。
  // 校园中心节点那套数据里没有接单关系，混在一起会让演示看起来像"接了单但图里没有边"。
  if (centerType === 'TASK' || centerType === 'Worker') {
    return mockDispatchGraph(centerType, centerId, depth, asOf)
  }
  if (centerType === 'Employee') return mockPeopleGraph('employee', centerId, depth)
  if (centerType === 'Doctor') return mockPeopleGraph('doctor', centerId, depth)
  resetSeed()
  const centerLabel = centerType === 'COURSE' ? 'Course' : centerType === 'CLUB' ? 'Club' : 'Student'
  const centerName = centerType === 'COURSE' ? COURSES[0] : centerType === 'CLUB' ? CLUBS[0] : '张三'
  const nodes = [{ id: `${centerType[0]}:${centerId}`, label: centerLabel, name: centerName, props: { deptName: '计算机学院', pagerank: 0.0021 } }]
  const edges = []

  // 1 跳：课程 / 社团 / 同班同学
  COURSES.slice(0, 5).forEach((c, i) => {
    const id = `C:10${i}`
    nodes.push({ id, label: 'Course', name: c, props: { credit: 3 + (i % 2), studentCount: 800 + i * 60 } })
    edges.push({ id: `E:c${i}`, source: `${centerType[0]}:${centerId}`, target: id, type: 'TAKES', props: { score: 70 + i * 3 } })
  })
  CLUBS.slice(0, 3).forEach((c, i) => {
    const id = `B:20${i}`
    nodes.push({ id, label: 'Club', name: c, props: { memberCount: 120 + i * 30 } })
    edges.push({ id: `E:b${i}`, source: `${centerType[0]}:${centerId}`, target: id, type: 'JOINS', props: {} })
  })

  // 2 跳：同学（通过共同课程）
  if (Number(depth) >= 2) {
    COURSES.slice(0, 3).forEach((c, i) => {
      const sid = `S:2021000${i + 2}`
      nodes.push({ id: sid, label: 'Student', name: name(), props: { deptName: pick(DEPTS), potential: Number((60 + rnd() * 35).toFixed(1)) } })
      edges.push({ id: `E:s${i}`, source: sid, target: `C:10${i}`, type: 'TAKES', props: { score: 80 + i } })
    })
  }

  // asOf 演示口径：距今超过 180 天的日期视为「当时只建了课程边」，社团边尚未建立。
  // 这样滑块拖到半年前能看到图变少，而不是任何日期都返回同一张图——演示才说明得了时间轴在起作用。
  let keptEdges = edges
  let asOfApplied = false
  if (asOf) {
    const days = dayjs().diff(dayjs(asOf), 'day')
    if (Number.isFinite(days)) {
      asOfApplied = true
      keptEdges = days > 180 ? edges.filter((e) => e.type !== 'JOINS') : edges
    }
  }
  const nodeIds = new Set([...keptEdges.map((e) => e.source), ...keptEdges.map((e) => e.target)])
  const keptNodes = nodes.filter((n) => nodeIds.has(n.id))
  return {
    nodes: keptNodes,
    edges: keptEdges,
    stats: { nodeCount: keptNodes.length, edgeCount: keptEdges.length, truncated: false, asOfApplied }
  }
}

// 服务派单场景的图：任务中心带 REQUIRES 技能与 ACCEPTS 接单边，接单者带 reliabilityScore。
// 有意让一个任务同时存在已关闭的历史接单段与未关闭的当前段：接单闭环的判定要点就是
// "历史段不算占用"，只给一条边演示不出这个区别。
export const mockDispatchGraph = (centerType = 'TASK', centerId = 'TK:9001', depth = 1, asOf = '') => {
  resetSeed()
  const workers = [
    { id: 'WK:3001', name: name(), props: { reliabilityScore: 82, acceptCount: 41, finishCount: 38 } },
    { id: 'WK:3002', name: name(), props: { reliabilityScore: 47, acceptCount: 12, finishCount: 9 } },
    { id: 'WK:3003', name: name(), props: { acceptCount: 0, finishCount: 0 } }
  ]
  const nodes = [
    { id: centerId, label: centerType === 'TASK' ? 'Task' : 'Worker', name: '周末搬家（3 公里内）', props: { budget: 120, distanceKm: 1.2, urgeLevel: 2, status: 'OPEN' } },
    ...workers.map((w) => ({ id: w.id, label: 'Worker', name: w.name, props: w.props })),
    { id: 'SK:4001', label: 'Skill', name: '搬运', props: {} }
  ]
  const edges = [
    { id: 'E:req', source: centerId, target: 'SK:4001', type: 'REQUIRES', props: {} },
    {
      id: 'E:acc-old',
      source: 'WK:3002',
      target: centerId,
      type: 'ACCEPTS',
      props: { acceptAt: '2026-11-10 09:20:00', quotePrice: 110, validFrom: '2026-11-10T09:20:00+08:00', validTo: '2026-11-12T18:00:00+08:00' }
    }
  ]
  if (centerType === 'TASK') {
    edges.push({
      id: 'E:acc-now',
      source: 'WK:3001',
      target: centerId,
      type: 'ACCEPTS',
      props: { acceptAt: '2026-11-24 14:05:00', quotePrice: 120, validFrom: '2026-11-24T14:05:00+08:00' }
    })
  } else {
    edges.push({ id: 'E:serves', source: centerId, target: 'AR:5001', type: 'SERVES', props: {} })
  }

  // 时间窗过滤与主图同口径：asOf 早于边的 validFrom 就不该出现
  let keptEdges = edges
  let asOfApplied = false
  if (asOf) {
    const t = dayjs(asOf)
    if (t.isValid()) {
      asOfApplied = true
      keptEdges = edges.filter((e) => {
        const from = e.props.validFrom ? dayjs(e.props.validFrom) : null
        const to = e.props.validTo ? dayjs(e.props.validTo) : null
        if (from && from.isAfter(t)) return false
        return !to || to.isAfter(t)
      })
    }
  }
  const nodeIds = new Set([centerId, ...keptEdges.flatMap((e) => [e.source, e.target])])
  const keptNodes = nodes.filter((n) => nodeIds.has(n.id))
  return {
    nodes: keptNodes,
    edges: keptEdges,
    stats: { nodeCount: keptNodes.length, edgeCount: keptEdges.length, truncated: false, asOfApplied }
  }
}

// §4.10 双边匹配演示数据：两侧分数独立生成，finalScore 取较小值，理由按分差最大的两项给出。
// 为什么不在演示里也取加权和：取最小值是这套评分的关键取舍，演示里改成加权和会让人误判线上口径。
export const mockBilateralMatch = (taskId = 'T:9001', top = 10) => {
  resetSeed()
  // 演示只给 3 个候选：与 mockDispatchGraph 里的接单者 id 对得上，信誉分才取得到
  const n = Math.min(Math.max(Number(top) || 10, 1), 3)
  const items = Array.from({ length: n }, (_, i) => {
    const demandSideScore = Number((0.55 + rnd() * 0.42).toFixed(2))
    const supplySideScore = Number((0.45 + rnd() * 0.5).toFixed(2))
    const finalScore = Math.min(demandSideScore, supplySideScore)
    const reasons = []
    if (demandSideScore >= supplySideScore) {
      reasons.push('技能匹配 ' + (2 + (i % 2)) + '/3')
      reasons.push('报价接受度 ' + Math.round(demandSideScore * 100) + '%')
      reasons.push('接单者侧受区域距离限制，总分取下限')
    } else {
      reasons.push('区域匹配 ' + (80 + i * 2) + '%')
      reasons.push('预计收入达标')
      reasons.push('需求方侧受技能覆盖限制，总分取下限')
    }
    return {
      workerId: 'WK:' + (3001 + i),
      workerName: name(),
      finalScore: Number(finalScore.toFixed(2)),
      demandSideScore,
      supplySideScore,
      reasons
    }
  })
  items.sort((a, b) => b.finalScore - a.finalScore)
  return {
    taskId,
    taskName: '周末搬家（3 公里内）',
    scorer: 'equal-weight',
    asOf: now(),
    items
  }
}

// §4.12 信誉演示数据：合成分由两个分项按证据权重推出，与后端 reputation = alpha*传播分 + (1-alpha)*先验同形。
// 演示里不直接写死合成分：写死会在调分项时出现"分项改了、合成分没变"的假一致。
export const mockReputation = (workerId = 'WK:3001') => {
  resetSeed()
  const idx = Number(String(workerId).replace(/[^0-9]/g, '')) || 3001
  const evidenceCount = [7, 1, 0][idx % 3]
  const ratingQuality = evidenceCount ? Number((0.72 + rnd() * 0.2).toFixed(4)) : 0.5
  const pagerankReputation = evidenceCount ? Number((0.55 + rnd() * 0.3).toFixed(4)) : 0
  const pagerank = Number((pagerankReputation * 0.0412).toFixed(6))
  const alpha = Math.min(1, evidenceCount / 3)
  const reputation = Number((alpha * pagerankReputation + (1 - alpha) * 0.5).toFixed(4))
  const reasons = []
  if (!evidenceCount) reasons.push('暂无已完成履约，按中性先验计分')
  else {
    reasons.push(evidenceCount + ' 次有效履约')
    reasons.push('平均评价 ' + (ratingQuality * 5).toFixed(1))
    reasons.push('覆盖 ' + Math.max(1, Math.round(evidenceCount / 2)) + ' 个需求方')
  }
  return {
    workerId,
    workerName: name(),
    reputation,
    ratingQuality: Number(ratingQuality.toFixed(4)),
    pagerankReputation: Number(pagerankReputation.toFixed(4)),
    pagerank,
    evidenceCount,
    coldStart: evidenceCount < 3,
    scorer: 'reputation-pagerank-v1',
    reasons
  }
}

export const mockReputationRank = (top = 20) => {
  const n = Math.min(Math.max(Number(top) || 20, 1), 3)
  const items = Array.from({ length: n }, (_, i) => mockReputation('WK:' + (3001 + i)))
  items.sort((a, b) => b.reputation - a.reputation || a.workerId.localeCompare(b.workerId))
  return { scorer: 'reputation-pagerank-v1', total: items.length, items }
}

// §4.13 事件写入审计演示数据。
// 四类都要出现：只有成功数据的面板看不出"跳过"和"重复投递"有没有被正确区分，
// 而这两个分类正是排障时最需要看到的。
export const mockEventAudit = (params = {}) => {
  resetSeed()
  const scenes = ['campus', 'service-dispatch', 'location-service']
  const types = ['TAKES', 'JOINS', 'ACCEPTS', 'TASK_COMPLETED', 'GRADUATES']
  const plan = [
    { status: 'APPLIED' },
    { status: 'APPLIED' },
    { status: 'APPLIED', skipped: true },
    { status: 'PENDING', duplicate: true },
    { status: 'FAILED', detail: 'Neo4j 事务超时' },
    { status: 'APPLIED' },
    { status: 'PENDING' }
  ]
  const items = plan.map((p, i) => ({
    eventKey: 'ev-' + String(1000 + i),
    sceneId: scenes[i % scenes.length],
    eventType: types[i % types.length],
    occurredAt: dayjs().subtract(i * 3, 'hour').format('YYYY-MM-DD HH:mm:ss'),
    traceId: 'trace-' + (9000 + i),
    ...p
  }))
  // 后端若已支持分页，会把 page/size 应用在服务端；演示里在同构数据上模拟同样的语义，
  // 免得演示时"翻了页还是同一批"——那会让人以为分页坏了
  const page = Math.max(1, Number(params.page) || 1)
  const size = Math.max(1, Number(params.size) || 20)
  const start = (page - 1) * size
  return {
    items: items.slice(start, start + size),
    total: items.length,
    page,
    size,
    pages: Math.max(1, Math.ceil(items.length / size)),
    dataAsOf: now()
  }
}

export const mockGraphTags = () => ({
  communityLabel: '考研党',
  communityId: 12,
  influence: 0.73,
  connectivity: { courseCount: 18, clubCount: 2, crossDeptCourses: 3 }
})

export const mockCourseRank = (top = 20) => {
  resetSeed()
  return COURSES.slice(0, Math.min(top, 10)).map((c, i) => ({
    rank: i + 1,
    courseId: 1001 + i,
    courseName: c,
    pagerank: Number((0.0182 - i * 0.0015).toFixed(4)),
    studentCount: 1203 - i * 90
  }))
}

export const mockCommunities = () =>
  COMMUNITY.map((label, i) => ({
    label,
    studentCount: [4210, 3860, 3120, 2810][i],
    avgPotential: [76.2, 74.8, 71.5, 62.3][i],
    topDepts: ['计算机学院', '数学学院']
  }))

export const mockRecommendCourses = (top = 10) => {
  resetSeed()
  return COURSES.slice(0, Math.min(top, 6)).map((c, i) => ({
    courseId: 1008 + i,
    courseName: c,
    score: Number((0.87 - i * 0.07).toFixed(2)),
    reason: `${12 - i} 位和你同为考研党的同学选了这门课`
  }))
}

export const mockRecommendClubs = (top = 10) =>
  CLUBS.slice(0, Math.min(top, 5)).map((c, i) => ({
    clubId: 2001 + i,
    clubName: c,
    score: Number((0.82 - i * 0.08).toFixed(2)),
    reason: `${8 - i} 位兴趣相近的同学加入了该社团`
  }))

// ============ realtime-service ============
/* 演示数据只有校园一套。企业/医院拿到学生记录，会把「学生2」当成离职风险员工或随访患者，
 * 这是一条编出来的结论，比空表更误导，所以非校园场景直接给空页。 */
export const mockWarnings = (page = 1, size = 20, status, sceneId = 'campus') => {
  if (sceneId !== 'campus') return { records: [], total: 0, page, size, pages: 0 }
  resetSeed()
  const total = 37
  const records = Array.from({ length: size }, (_, i) => {
    const idx = (page - 1) * size + i
    const st = status || pick(['PENDING', 'FOLLOWING', 'CLOSED'])
    return {
      warningId: 9001 + idx,
      studentId: 20210001 + idx,
      studentName: name(),
      className: '软工 21' + String((idx % 6) + 1).padStart(2, '0'),
      ruleCode: pick(['LOW_CONSUME_3D', 'FAIL_COURSE_2', 'LIB_ABSENT_14D']),
      level: pick(['HIGH', 'MEDIUM', 'LOW']),
      status: st,
      occurredAt: hoursAgo(idx * 2 + 1),
      detail: { days: ['2026-11-20', '2026-11-21', '2026-11-22'], amounts: ['8.50', '6.00', '0.00'] }
    }
  })
  return { records, total, page, size, pages: Math.ceil(total / size) }
}

export const mockWarningDetail = (id) => ({
  warningId: Number(id) || 9001,
  studentId: 20210001,
  studentName: '张三',
  className: '软工 2101',
  ruleCode: 'LOW_CONSUME_3D',
  level: 'HIGH',
  status: 'PENDING',
  occurredAt: hoursAgo(6),
  detail: { days: ['2026-11-20', '2026-11-21', '2026-11-22'], amounts: ['8.50', '6.00', '0.00'] },
  followUps: [
    { followUpId: 501, remark: '已电话联系学生本人', nextFollowAt: hoursAgo(-24), createdAt: hoursAgo(4), operator: '王辅导员' }
  ],
  version: 1
})

export const mockLibGate = (hours = 24) => {
  resetSeed()
  const points = Array.from({ length: Math.min(hours, 24) }, (_, i) => {
    const h = dayjs().subtract(hours - i - 1, 'hour')
    return { hour: h.format('YYYY-MM-DD HH:00'), count: 20 + Math.round(rnd() * 180) }
  })
  return { unit: 'hour', points, currentHour: points[points.length - 1]?.count || 0, dataAsOf: now() }
}

export const mockRealtimeRank = (type = 'course', top = 10) => {
  resetSeed()
  const base = type === 'club' ? CLUBS : COURSES
  return base.slice(0, Math.min(top, base.length)).map((n, i) => ({
    rank: i + 1,
    id: 1001 + i,
    name: n,
    score: 9821 - i * 420,
    trend: pick(['up', 'down', 'flat'])
  }))
}

export const mockRealtimeRules = () => [
  { ruleCode: 'LOW_CONSUME_3D', ruleName: '连续 3 天低消费', enabled: true, params: { days: 3, amount: '10.00', timezone: 'Asia/Shanghai' } },
  { ruleCode: 'FAIL_COURSE_2', ruleName: '不及格课程 ≥2 门', enabled: true, params: { threshold: 2 } },
  { ruleCode: 'LIB_ABSENT_14D', ruleName: '连续 14 天未入馆', enabled: true, params: { days: 14 } }
]

export const mockRealtimeMetrics = () => ({
  todayConsumeTotal: '128900.50',
  activeStudentCount: 8342,
  warningCount: 37,
  dataAsOf: now()
})

// ============ ai-service ============
export const mockNl2sql = (question) => ({
  sql: 'SELECT dept_name, COUNT(*) AS c FROM v_student_portrait GROUP BY dept_name ORDER BY c DESC LIMIT 200',
  columns: ['dept_name', 'c'],
  rows: DEPTS.slice(0, 6).map((d, i) => [d, 3201 - i * 420]),
  rowCount: 6,
  execMs: 87,
  truncated: false,
  chartSuggestion: { type: 'bar', x: 'dept_name', y: 'c' },
  explanation: `各学院学生人数分布（问题：${question}）`,
  modelUsed: 'qwen2.5:7b-instruct-q4_K_M'
})

export const mockPortraitReport = (sid) => ({
  studentId: Number(sid) || 20210001,
  generatedAt: now(),
  summary: '该生学业表现稳定，专业核心课程成绩位于专业前 20%，近 90 天借阅 8 本，阅读习惯良好，实践参与度较高。',
  highlights: ['GPA 3.42，位于专业前 20%', '近 90 天借阅 8 本，阅读习惯良好', '参与科技创新协会 2 年'],
  suggestions: ['建议参与学科竞赛提升实践能力', '可尝试跨院系选修数据类课程'],
  metricsSnapshot: { gpa: 3.42, potentialScore: 78.4, activityLevel: 'HIGH' },
  dataAsOf: dayjs().subtract(1, 'day').format('YYYY-MM-DD') + ' 02:15:00',
  disclaimer: '本报告由 AI 基于历史数据生成，仅供参考，不作为学业评价依据。',
  modelUsed: 'qwen2.5:7b-instruct-q4_K_M'
})

export const mockModerate = (text) => {
  const hits = ['赌博', '代考'].filter((w) => (text || '').includes(w))
  return {
    riskLevel: hits.length ? 'HIGH' : 'LOW',
    hitWords: hits,
    sentiment: 'NEUTRAL',
    suggestion: hits.length ? 'REJECT' : 'PASS',
    needManualReview: hits.length > 0,
    engine: 'STATIC_WORDS'
  }
}

export const mockModelStatus = () => ({
  primary: 'qwen2.5:7b-instruct-q4_K_M',
  fallback: 'qwen2.5:3b-instruct-q4_K_M',
  primaryHealthy: true,
  activeModel: 'qwen2.5:7b-instruct-q4_K_M',
  concurrencyLimit: 2,
  queueSize: 0,
  gpuMemUsedMb: 4820
})

// ============ 场景配置与隐私口径（§4.8）============
// 三条场景包的字段与 config/engine/scenes/*.json 对齐；改配置时这里要同步改，否则演示与真实不一致。
/* entities 与 ui 都照 config/engine/scenes/*.json 抄一份：
 * 演示态下若这里没有企业/医院，切过去后节点类型下拉与「我的档案」会退回校园口径。
 * sampleId 是图上真实存在的业务主键，前端据此预填中心 ID——不能用 label 冒充。 */
const SCENE_PROFILE = {
  campus: {
    name: '校园关系画像',
    status: 'active',
    privacy: { piiAttributes: [], mask: 'none', crossSceneSharing: false },
    entities: [
      { key: 'student', label: '学生', graphLabel: 'Student', sampleId: '20210001' },
      { key: 'course', label: '课程', graphLabel: 'Course', sampleId: '3001' },
      { key: 'teacher', label: '教师', graphLabel: 'Teacher', sampleId: '7001' },
      { key: 'club', label: '社团', graphLabel: 'Club', sampleId: '9001' }
    ],
    ui: {
      persona: { label: '学生端', me: '我的画像', peer: '同学' },
      nav: ['portrait', 'graph', 'recommend', 'assistant', 'messages'],
      labels: { graph: '知识图谱', portrait: '我的画像', messages: '站内消息' },
      capabilities: []
    }
  },
  'service-dispatch': { name: '服务接单', status: 'draft', privacy: { piiAttributes: [], mask: 'none', crossSceneSharing: false } },
  'location-service': { name: '位置服务', status: 'draft', privacy: { piiAttributes: ['lastFixAt', 'lng', 'lat'], mask: 'mask', crossSceneSharing: false } },
  enterprise: {
    name: '企业组织关系',
    status: 'active',
    privacy: { piiAttributes: [], mask: 'none', crossSceneSharing: false },
    entities: [
      { key: 'employee', label: '员工', graphLabel: 'Employee', sampleId: '1001' },
      { key: 'department', label: '部门', graphLabel: 'Department', sampleId: '20' },
      { key: 'project', label: '项目', graphLabel: 'Project', sampleId: '300' },
      { key: 'role', label: '岗位', graphLabel: 'JobRole', sampleId: '40' },
      { key: 'office', label: '办公点', graphLabel: 'Office', sampleId: '50' }
    ],
    ui: {
      persona: { label: '员工端', me: '我的档案', peer: '同事' },
      nav: ['graph', 'assistant', 'messages', 'org', 'profile'],
      labels: { graph: '组织关系图谱', assistant: 'AI 助手', messages: '站内消息', org: '组织架构', profile: '我的档案' },
      capabilities: ['组织影响力排序', '协作社群发现', '流失风险预警']
    }
  },
  hospital: {
    name: '医院诊疗关系',
    status: 'active',
    privacy: { piiAttributes: ['ageYears'], mask: 'hash', crossSceneSharing: false },
    entities: [
      { key: 'patient', label: '患者', graphLabel: 'Patient', sampleId: '8001' },
      { key: 'doctor', label: '医生', graphLabel: 'Doctor', sampleId: '7001' },
      { key: 'department', label: '科室', graphLabel: 'ClinicDept', sampleId: '6001' },
      { key: 'visit', label: '就诊', graphLabel: 'Visit', sampleId: '9001' },
      { key: 'prescription', label: '处方', graphLabel: 'Prescription', sampleId: 'A001' }
    ],
    ui: {
      persona: { label: '医护端', me: '我的排班', peer: '同事' },
      nav: ['graph', 'assistant', 'messages', 'timeline', 'shift'],
      labels: { graph: '诊疗关系图谱', assistant: 'AI 助手', messages: '站内消息', timeline: '诊疗时间线', shift: '我的排班' },
      capabilities: ['诊疗关系图谱', '高危患者随访优先级', '依从性预警']
    }
  }
}
let demoSceneId = 'campus'

export const mockSceneCurrent = () => {
  const p = SCENE_PROFILE[demoSceneId]
  return {
    source: 'mock',
    sceneId: demoSceneId,
    name: p.name,
    version: '1.0.0',
    status: p.status,
    tenantId: 'default',
    entityTypes: (p.entities || []).map((e) => ({ key: e.key, label: e.label, graphLabel: e.graphLabel, sampleId: e.sampleId })),
    ui: p.ui ? { ...p.ui } : undefined,
    entityCount: 6,
    relationCount: 7,
    eventCount: 5,
    metricCount: 6,
    ruleCount: 4,
    viewCount: 5,
    weightSum: 1,
    file: 'config/engine/scenes/' + demoSceneId + '.json',
    privacy: { ...p.privacy }
  }
}

export const mockSceneList = () => ({
  scenes: ['campus', 'enterprise', 'hospital'],
  tenantId: 'default',
  defaultScene: 'campus',
  /* 与 config/engine/runtime.json 的 positionSource.kind 保持一致。
   * 这个字段是「演示数据声称的位置源类型」，check-scene-panel 会拿它跟真实配置比对；
   * 配置切到 amap 后这里还写 mock，就变成演示数据在说一件与事实不符的事。 */
  positionSourceKind: 'amap',
  positionSourceKeyEnv: 'AMAP_KEY',
  source: 'mock'
})

// ============ notification-service ============
export const mockMessages = () => ({
  records: [
    { msgId: 'n-001', msgType: 'WARNING', title: '困难学生预警', content: '张三连续 3 天消费低于 10 元', read: false, createdAt: hoursAgo(1), bizId: 9001 },
    { msgId: 'n-002', msgType: 'NOTICE', title: '系统通知', content: '本周画像批处理已完成', read: true, createdAt: hoursAgo(6), bizId: null }
  ],
  total: 2, page: 1, size: 20, pages: 1
})

export const mockUnread = () => ({ total: 5, byType: { WARNING: 2, NOTICE: 3, SYSTEM: 0 } })

// ============ analytics-service ============
export const mockScreenOverview = () => {
  resetSeed()
  const growthTrend = Array.from({ length: 30 }, (_, i) => ({
    date: dayjs().subtract(29 - i, 'day').format('YYYY-MM-DD'),
    count: 18000 + i * 68 + int(-60, 60)
  }))
  const deptDistribution = DEPTS.map((d, i) => ({
    deptName: d,
    count: 3201 - i * 310,
    ratio: Number(((3201 - i * 310) / 20000).toFixed(4))
  }))
  const activityHeatmap = []
  DEPTS.slice(0, 5).forEach((d) => {
    ;[2021, 2022, 2023, 2024].forEach((g) => {
      activityHeatmap.push({ deptName: d, grade: g, value: Number((0.25 + rnd() * 0.7).toFixed(2)) })
    })
  })
  return {
    kpi: { studentTotal: 20000, activeToday: 8342, warningToday: 37, avgPotential: 71.3 },
    growthTrend,
    deptDistribution,
    hotCourses: COURSES.slice(0, 8).map((c, i) => ({ courseName: c, pagerank: Number((0.0182 - i * 0.0015).toFixed(4)), studentCount: 1203 - i * 80 })),
    activityHeatmap,
    graphSummary: { nodeCount: 31200, edgeCount: 156000, communities: 12 },
    realtimeWarnings: Array.from({ length: 6 }, (_, i) => ({
      warningId: 9001 + i,
      studentName: name(),
      level: pick(['HIGH', 'MEDIUM', 'LOW']),
      occurredAt: hoursAgo(i * 1.5)
    })),
    dataAsOf: {
      portrait: dayjs().subtract(1, 'day').format('YYYY-MM-DD') + ' 02:15:00',
      realtime: now()
    },
    // 演示数据与真实契约同形（S-01/S-03）：sources 全 real、推演块显式声明，
    // 前端对两种数据源走同一套降级/推演标注逻辑
    sources: { user: 'real', graphOverview: 'real', graphRank: 'real', realtime: 'real' },
    derivedBlocks: ['growthTrend', 'deptDistribution', 'activityHeatmap']
  }
}

export const mockStat = (metric, from, to) => {
  resetSeed()
  const n = 30
  const series = Array.from({ length: n }, (_, i) => ({
    x: dayjs().subtract(n - 1 - i, 'day').format('YYYY-MM-DD'),
    y: Math.round(300 + rnd() * 900)
  }))
  return { metric, series, dataAsOf: now() }
}

// —— 实时用：每 5s 生成一个新的入馆/消费点，供折线图滚动 ——
export const mockRealtimeTick = () => ({
  hour: dayjs().format('YYYY-MM-DD HH:mm:ss'),
  count: 120 + Math.round(Math.random() * 120),
  consume: Number((Math.random() * 3000 + 1200).toFixed(2))
})
