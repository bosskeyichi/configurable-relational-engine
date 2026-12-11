#!/usr/bin/env node
// 前端契约自检（无需后端即可运行，可直接接入 CI / T6 质量门）
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = dirname(fileURLToPath(import.meta.url)) + '/..'
const repoRoot = root + '/..'
const errors = []
const warnings = []

function walk(dir, out = []) {
  for (const f of readdirSync(dir)) {
    const p = join(dir, f)
    if (statSync(p).isDirectory()) walk(p, out)
    else if (f.endsWith('.js') || f.endsWith('.vue')) out.push(p)
  }
  return out
}

const files = walk(join(root, 'src'))
const apiSrc = readFileSync(join(root, 'src/api/index.js'), 'utf8')
const contract = readFileSync(join(repoRoot, 'docs/API契约.md'), 'utf8')

const seen = new Set()
for (const line of apiSrc.split(String.fromCharCode(10))) {
  const idx = line.indexOf("url: '")
  if (idx < 0) continue
  const rest = line.slice(idx + 6)
  const end = rest.indexOf("'")
  if (end < 0) continue
  let path = rest.slice(0, end)
  path = path.split('/${')[0]
  if (path.startsWith('/')) seen.add(path)
}

let checked = 0
// 契约登记滞后于实现的接口曾经列在这里并打 WARN。
// 信誉两条已在 §4.14/§4.15、审计 events 已在 §4.12 登记，白名单清空；
// 新增接口一律先落契约再接前端，不再留后置登记的口子。
// 接单闭环写接口（§4.11 发布/接单/完成/评价）由 backend 在 t4 实现，
// 契约正文尚未登记，登记须走 CC-00x 变更流程（契约冻结规则）。
// 这里打 WARN 不拦门禁：接口已实现且前端已接入，拦下来只会让门禁长期红着，
// 反而掩盖真正的新增未登记接口。登记完成后从此白名单移除。
const CONTRACT_PENDING = new Set([
  // tenants/guards 与 tenants/:tenantId/usage 已于 CC-012 正式登记（§0.7 改为已实现状态），
  // 从本白名单移除。移除本身就是"登记完成"的验证：如果契约里没有这两条路径，
  // 下面的循环会把它们记成 errors 而不是 warnings，门禁立刻变红。
  '/graph/order/publish',
  '/graph/order/accept',
  '/graph/order/complete',
  '/graph/order/review',
  '/graph/order/cancel'
])

for (const p of seen) {
  const key = p.replace(/^\//, '')
  if (contract.includes('/' + key)) {
    checked++
  } else if (CONTRACT_PENDING.has(p)) {
    warnings.push('契约尚未登记，待登记后从白名单移除：' + p)
  } else {
    errors.push('接口路径不在契约中：' + p)
  }
}

for (const f of files) {
  const s = readFileSync(f, 'utf8')
  if (f.endsWith('.vue') && s.includes('v-html')) errors.push('禁止使用 v-html（架构 §9.4）：' + f.replace(root, 'frontend'))
  if (!f.endsWith('.vue') || f.includes('components')) continue
  if (s.includes('EChartsBase') && !s.includes('AsOfTag') && !s.includes('ChartCard')) {
    warnings.push('含图表但未标注数据截至：' + f.replace(root, 'frontend'))
  }
}

const graphView = readFileSync(join(root, 'src/views/student/GraphView.vue'), 'utf8')
if (!graphView.includes('depth.value) > 2') && !graphView.includes('Math.min(2')) {
  errors.push('GraphView 未限制图查询深度 <= 2（确认 Q-A）')
}

// —— S4 第三轮：asOf 入参与供需双边匹配展示（契约 §4.1 / §4.10）——
// asOf 只在开关打开时随查询发出：带着空串发出去和「看当前图」不是一回事，后端会按非法时刻处理
if (!apiSrc.includes('asOf')) errors.push('api 层缺少 asOf 入参（§4.1）')
if (!/asOf \? \{ asOf \} : \{\}/.test(apiSrc)) errors.push('api 层 asOf 未按非空才传处理（§4.1）')
if (!graphView.includes('asOf')) errors.push('GraphView 未传 asOf（§4.1）')
// centerType 校验已放宽到场景目录，前端写死五类就等于把硬编码挪了个地方
if (!graphView.includes('allow-create')) errors.push('GraphView 的 centerType 未允许手工输入（§4.1 类型随场景变化）')
if (!graphView.includes('TYPE_NOT_IN_CATALOG')) errors.push('GraphView 未处理 40001（centerType 不在场景目录）')

if (!apiSrc.includes('/graph/recommend/match')) errors.push('api 层缺少双边匹配主路径（§4.10）')
if (!contract.includes('/api/graph/recommend/match')) errors.push('双边匹配未登记到契约 §4.10')
for (const field of ['finalScore', 'demandSideScore', 'supplySideScore', 'reasons']) {
  if (!graphView.includes(field)) errors.push('匹配结果未展示字段：' + field + '（§4.10）')
}
// 取最小值是这套评分的关键取舍：展示层若写成加权和，读的人会误判线上口径
if (!graphView.includes('较小值')) errors.push('匹配面板未说明总分取两侧较小值（§4.10）')

const mockSrc = readFileSync(join(root, 'src/utils/mock.js'), 'utf8')
if (!/finalScore = Math\.min\(demandSideScore, supplySideScore\)/.test(mockSrc)) {
  errors.push('演示数据的 finalScore 未取 min，与 §4.10 口径不一致')
}

// —— t13 第四轮：接单闭环与信誉展示（服务派单场景）——
// 闭环按 ACCEPTS 边的开闭判定，不读 task.status：状态枚举由场景配置决定，
// 前端再写死一份枚举，换场景就会把"已接单"显示成"待接单"。
if (!graphView.includes('acceptStageOf')) errors.push('GraphView 未按 ACCEPTS 边推导接单闭环状态')
if (!graphView.includes('ongoingAcceptWorkers')) errors.push('GraphView 未展示当前接单者（只到场段，不含历史段）')
if (!graphView.includes('reputationViewOf')) errors.push('GraphView 未展示接单者信誉分')
if (!graphView.includes('dimensions')) errors.push('GraphView 未展示信誉的两个分项（K-01 拆两分）')
if (graphView.includes('task.status ===')) errors.push('GraphView 用 task.status 判定接单闭环，与场景枚举耦合')
const acceptFlow = readFileSync(join(root, 'src/utils/acceptFlow.js'), 'utf8')
if (!acceptFlow.includes('ACCEPTS')) errors.push('acceptFlow 未使用 ACCEPTS 关系名')
// 信誉归一化必须与后端需求侧同一换算（raw/100 再夹到 [0,1]），否则展示与排序互相打脸
if (!/REPUTATION_DIVISOR = 100/.test(acceptFlow)) errors.push('信誉归一化分母不是 100，与后端可靠性裁剪口径不一致')
// 信誉缺失时不能拿 ratingScore 兜底：两者量纲不同（星级 0-5 vs 可靠度 0-100），
// 静默替换会让「信誉 4.2」看起来像 4.2%，比显示"未记录"更容易误导
if (/props\.ratingScore|!== undefined \? props\.ratingScore/.test(acceptFlow)) {
  errors.push('acceptFlow 用 ratingScore 兜底信誉，量纲不同会造成误读')
}

// —— t19 第五轮：事件写入审计只读面板 ——
const auditView = readFileSync(join(root, 'src/views/admin/AuditView.vue'), 'utf8')
const auditLib = readFileSync(join(root, 'src/utils/auditView.js'), 'utf8')
// 五类按设计 §2.1 对齐：APPLIED/PENDING/STUCK/FAILED/DUPLICATE。
// PENDING 必须拆出 STUCK（超过阈值视为进程崩溃残留），DUPLICATE 来自独立计数表而非 event_log，
// 少任何一类都会让排障时分不清"还在跑"与"卡死了"、或把幂等命中读成写入成功。
for (const key of ['APPLIED', 'PENDING', 'STUCK', 'FAILED', 'DUPLICATE']) {
  if (!auditLib.includes(key)) errors.push('审计分类缺少：' + key)
}
// 未知取值必须不归类（返回 null）并由汇总单列，不能并入写入成功：
// 把不确定的算成成功会让成功率虚高，而虚高的成功率比缺数据显示更危险
if (!/return null/.test(auditLib)) errors.push('审计分类缺少未知取值兜底（应返回 null，不得并入写入成功）')
if (!auditLib.includes('unclassified')) errors.push('汇总未单列未归入项，未知取值会被悄悄吞掉')
// 审计面板只读：出现写接口说明越界了
for (const forbidden of ['auditApi.clear', 'auditApi.delete', 'auditApi.retry', 'method: \'post\'']) {
  if (auditView.includes(forbidden)) errors.push('审计面板出现写入口：' + forbidden)
}
if (!/graphApi\.eventAudit/.test(auditView)) errors.push('审计面板未走 graphApi.eventAudit')
if (!apiSrc.includes('/graph/audit/events')) errors.push('api 层缺少事件审计接口')
if (!auditView.includes('el-pagination')) errors.push('审计面板缺少分页')
for (const anchor of ['sceneId', 'eventType', 'category', 'timeRange']) {
  if (!auditView.includes(anchor)) errors.push('审计面板缺少过滤维度：' + anchor)
}
if (!auditView.includes('待对齐')) errors.push('审计面板未标注待对齐口径')

// —— 第十一轮实际体验审查修复（A-02/U-01/U-02/U-03/V-02）——
const requestSrc = readFileSync(join(root, 'src/utils/request.js'), 'utf8')
// U-03：默认数据模式必须是 real。auto 会在后端全挂时用演示数据补满页面，掩盖「后端一个都没通」。
if (!/import\.meta\.env\.VITE_DATA_MODE \|\| 'real'/.test(requestSrc)) {
  errors.push('DATA_MODE 默认不是 real（U-03：默认降级演示会掩盖后端故障）')
}
// U-02：请求成功必须清演示角标。角标语义是「当前这屏是不是演示数据」，不是「历史上失败过」。
if (!/await service\(config\)[\s\S]{0,160}resetMock\(\)/.test(requestSrc)) {
  errors.push('request 成功路径未调用 resetMock()（U-02：角标一次失败永久挂着）')
}
// §80：登录页不得出现任何口令字面量、口令默认值与自动登录入口。
// 第二十一轮确认收紧：页面不展示账号密码，演示账号名与账号一并从页面移除，
// 判据回到「页面不出现任何演示账号」，只留账号由管理员开通的说明。
const loginSrc = readFileSync(join(root, 'src/views/login/LoginView.vue'), 'utf8')
if (/student123|teacher123|counselor123|admin123|Campus@2026|mockDemoUsers|demoUsers|auto=/.test(loginSrc)) {
  errors.push('LoginView 残留口令字面量或演示口令（§80：页面不得出现口令）')
}
if (/route\.query\.auto|function fill\(/.test(loginSrc)) {
  errors.push('LoginView 保留一键填充或 ?auto= 自动登录入口（§80）')
}
// 判据放在「不出现」这一侧：换个常量名把演示账号加回页面同样算违规。
if (/DEMO_ACCOUNTS|chooseAccount|demo-acc/.test(loginSrc)) {
  errors.push('LoginView 仍在页面上列演示账号（第二十一轮确认：账号由管理员开通，页面不得展示）')
}
// U-01：审计面板与后端 AuditController 同口径（ADMIN-only），前端不得比后端更松。
const routerSrc = readFileSync(join(root, 'src/router/index.js'), 'utf8')
if (!/admin\/audit[\s\S]{0,420}roles: \[ROLE\.ADMIN\]/.test(routerSrc)) {
  errors.push('审计路由未与后端 ADMIN-only 口径对齐（U-01）')
}
// S-01/S-03：大屏必须消费 sources/derivedBlocks 并对 null 显示占位符，不得编造数字。
const screenSrc = readFileSync(join(root, 'src/views/screen/ScreenView.vue'), 'utf8')
for (const anchor of ['sources', 'derivedBlocks', 'gs-empty', 'chart-empty', 's-degrade']) {
  if (!screenSrc.includes(anchor)) errors.push('大屏缺少降级/推演标注锚点：' + anchor)
}
// —— O-2：演示降级提示必须是页面级横幅并给出失败接口明细 ——
const appShell = readFileSync(join(root, 'src/App.vue'), 'utf8')
if (appShell.includes('demo-badge')) {
  errors.push('App.vue 仍保留右下角演示角标（O-2：应升级为页面级横幅）')
}
if (!appShell.includes('demo-banner')) errors.push('App.vue 缺少页面级演示降级横幅（O-2）')
if (!appShell.includes('demoFailures')) errors.push('App.vue 横幅未接入失败接口明细（O-2）')
if (!requestSrc.includes('failures')) errors.push('request 未记录失败接口明细（O-2）')
if (!/markMock\(config, err\)/.test(requestSrc)) errors.push('markMock 未携带接口与错误详情（O-2）')

const required = [
  'src/utils/request.js', 'src/utils/websocket.js', 'src/router/index.js',
  'src/components/EChartsBase.vue', 'src/components/StarMap3D.vue', 'src/components/AiChat.vue',
  'src/views/screen/ScreenView.vue', 'src/views/student/PortraitView.vue', 'src/views/admin/WarningsView.vue',
  'src/views/admin/SettingsView.vue'
]

// —— 位置源与隐私面板（R5）：只读展示，写入路径在配置文件 ——
const settings = readFileSync(join(root, 'src/views/admin/SettingsView.vue'), 'utf8')
for (const anchor of ['positionSourceKind', 'positionSourceKeyEnv', 'piiAttributes', 'crossSceneSharing', 'mask']) {
  if (!settings.includes(anchor)) errors.push('设置页未展示位置源/隐私字段：' + anchor)
}
if (!settings.includes('PRODUCT_NAME')) errors.push('设置页标题未使用 PRODUCT_NAME 常量')
// 位置源与隐私属于运行期配置，前端不得提供写入入口：出现这些调用说明越界了
for (const forbidden of ['sceneApi.switch', 'sceneApi.rollback', 'positionSource.set', 'runtime.json 写入']) {
  if (settings.includes(forbidden)) errors.push('设置页出现越界写入口：' + forbidden)
}
if (!apiSrc.includes('sceneApi')) errors.push('api 层缺少 sceneApi（§4.8）')
for (const path of ['/graph/scene/current', '/graph/scene/list']) {
  if (!apiSrc.includes(path)) errors.push('api 层缺少场景接口：' + path)
  if (!contract.includes(path)) errors.push('场景接口未登记到契约 §4.8：' + path)
}

// 禁课程字样：产品化交付物不得出现这些词
const BANNED = ['毕' + '设', '毕业' + '设计', '课程' + '作业', '大' + '作业', '答' + '辩', '指导' + '教师']
for (const f of files) {
  const s2 = readFileSync(f, 'utf8')
  for (const w of BANNED) if (s2.includes(w)) errors.push('交付物含课程类字样：' + f.replace(root, 'frontend') + ' :: ' + w)
}
for (const r of required) {
  try { statSync(join(root, r)) } catch { errors.push('缺少必需文件：' + r) }
}

// —— 第十轮：推荐页三区块必须各自隔离失败 ——
// 管理员没有学生档案，「可能认识的同学」那条必然失败。三条挤在同一个 try 里时，
// 这一条会把已经拿到的课程、社团一起丢掉，页面回落成「没有可展示的推荐」，
// 与 check-ui.mjs 里「管理员按可见范围内第一个学生出数」的约定相反。
const recommendSrc = readFileSync(join(root, 'src/views/student/RecommendView.vue'), 'utf8')
if (!recommendSrc.includes('settleSection')) {
  errors.push('推荐页未按区块隔离取数失败（第十轮阶段 1 门禁：同学一条失败会清空课程/社团）')
}
if (/try \{[\s\S]{0,400}recommendCourses[\s\S]{0,400}classmates/.test(recommendSrc)) {
  errors.push('推荐页把课程、社团、同学写在同一个 try 里，一失败全部丢弃')
}
if (!/mateEmpty/.test(recommendSrc)) {
  errors.push('推荐页未区分「同学圈不存在」与「暂无同学推荐」两种空态')
}

console.log('[契约自检] 扫描 ' + files.length + ' 文件，接口路径 ' + checked + '/' + seen.size + ' 命中契约')
warnings.forEach((w) => console.log('  WARN ' + w))
if (errors.length) {
  errors.forEach((e) => console.error('  FAIL ' + e))
  process.exit(1)
}
console.log('[契约自检] 全部通过')
