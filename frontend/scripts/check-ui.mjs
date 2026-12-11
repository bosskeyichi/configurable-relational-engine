#!/usr/bin/env node
// 界面实走冒烟：按角色打开各页，收集控制台错误、页面异常与关键元素是否渲染。
//
// 为什么要有它：去 AI 味改的是观感与文案，纯静态检查抓不到「页面白屏」「标签墙还在」这类问题。
// 这个脚本不判断美丑，只保证每页能打开、没有运行时报错、期望的形态（可见 / 403 / 空态）成立。
//
// 按角色配置期望，而不是所有页面统一断言关键元素：
//   同一个地址在不同角色下本来就该有不同的正确结果——
//   学生进管理页应当是 403，管理员进画像应当是空态。
//   把 403 和空态判成失败，等于让门禁去要求「所有人看到同一屏」，那才是真缺陷。
//
// 用法（需先起 vite dev 或 preview）：
//   UI_PASSWORD=... node scripts/check-ui.mjs
//   node scripts/check-ui.mjs --base=http://127.0.0.1:4173
import { chromium } from 'playwright'
import { mkdirSync, readdirSync, existsSync, readFileSync, copyFileSync, statSync, utimesSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

// Playwright 的默认 headless 走 chrome-headless-shell（软件渲染）。软件渲染下 WebGL 的
// ReadPixels 会周期性抛 GPU stall 性能告警，且渲染时序与真实浏览器不同。门禁要测的是
// 用户实际会看到的渲染路径，所以优先用完整 chrome；UI_CHROMIUM 显式指定时以它为准。
function resolveFullChromium() {
  const home = process.env.LOCALAPPDATA || join(process.env.USERPROFILE || '', 'AppData', 'Local')
  const root = join(home, 'ms-playwright')
  if (!existsSync(root)) return ''
  const revs = readdirSync(root)
    .filter((n) => /^chromium-\d+$/.test(n))
    .sort((a, b) => Number(b.split('-')[1]) - Number(a.split('-')[1]))
  for (const r of revs) {
    const candidate = join(root, r, 'chrome-win64', 'chrome.exe')
    if (existsSync(candidate)) return candidate
  }
  return ''
}

const root = dirname(fileURLToPath(import.meta.url)) + '/..'
/* 跑之前先 touch 一次源码：ops 编辑工具会保留原 mtime，而 vite 按 mtime 判缓存，
 * 不 touch 的话页面实走跑的是旧代码，门禁全绿但改动其实没被验证过。
 * 实测踩过：协作页改了三轮，浏览器一直显示旧数字。 */
function touchSources(dir) {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name)
    const st = statSync(p)
    if (st.isDirectory()) {
      if (name !== 'node_modules') touchSources(p)
    } else if (/\.(vue|js|mjs|css)$/.test(name)) {
      try { utimesSync(p, new Date(), new Date()) } catch { /* 只读文件跳过 */ }
    }
  }
}
try { touchSources(join(root, 'src')) } catch { /* 拿不到源码目录时不影响主流程 */ }

const shotDir = join(root, '.ui-shots')
const baselineDir = join(shotDir, 'baseline')
mkdirSync(shotDir, { recursive: true })

/** 截图基线差异（非严格模式下只提示，不阻断）。 */
const baselineDiffs = []

/** 逐字节比较两份 Buffer；先比长度再比内容，避免大图无谓全扫。 */
function buffersEqual(a, b) {
  if (a.length !== b.length) return false
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false
  return true
}

const arg = process.argv.find((a) => a.startsWith('--base='))
const BASE = arg ? arg.slice(7) : 'http://127.0.0.1:5173'
// 路由用 hash 模式：直接访问路径名会落到 404，必须走 /#/path
const url = (path) => BASE + '/#' + path
const ACCOUNT = process.env.UI_ACCOUNT || process.env.ACC_ADMIN || 'admin'
// 口令只从环境变量注入：把演示口令写进源码，会让「登录成功」掩盖后端未接通
const PASSWORD = process.env.UI_PASSWORD || process.env.DEMO_PWD || ''
if (!PASSWORD) {
  console.error('[界面实走] 缺少真实登录口令：请设置 UI_PASSWORD 或 DEMO_PWD')
  process.exit(2)
}

// 就绪判定不靠固定 sleep：固定 sleep 在慢机器上必然误报（本机 graph-service 主机名
// 首解析实测 7.29s，而旧脚本只等 2.2s），在快机器上又白等。这里等的是本页真实的终态元素，
// 超时值只是上限，不是期望值。
// 网络静默窗口用于「元素已到、请求还在飞」的间隙：页面锚点出现后仍可能有请求失败要记进控制台。
const READY_TIMEOUT = Number(process.env.UI_READY_TIMEOUT || 20000)
const QUIET_TIMEOUT = Number(process.env.UI_QUIET_TIMEOUT || 5000)

/**
 * 等页面定型：先等本页的终态元素出现，再等网络静默。
 * @param {import('playwright').Page} page
 * @param {{ expect: string, anchors?: string[] }} spec
 */
async function waitPageReady(page, spec) {
  /* page-or-denied：带 page 键的行业页只在对应场景启用，当前场景不提供时
   * 落到 403 是正确行为。就绪信号要同时接受「页面根元素」与「无权访问页」。 */
  const ready = spec.expect === 'denied'
    ? '.forbidden'
    : spec.expect === 'page-or-denied'
      ? '.forbidden, ' + spec.anchors.join(', ')
      : spec.anchors.join(', ')
  await page.waitForSelector(ready, { timeout: READY_TIMEOUT })
  // 轮询页（大屏 60s、实时 5s）在这个窗口内也会静默，不会拖到超时；
  // 拿不到静默不算失败——就绪已由上面的元素保证，这里只用来少漏控制台错误。
  await page.waitForLoadState('networkidle', { timeout: QUIET_TIMEOUT }).catch(() => {})
}

// expect: page = 页面可见；denied = 角色无权限，应落到无权访问页；empty = 该角色本就没有这类数据
// anchors: 该形态的终态元素，同时也是就绪信号
// mustContain / mustNotContain: 正文文案判据，用来把「空态」与「错误态」分开
// forbidSelectors: 出现即判失败的元素（例如错误态容器）
//
// 同一批地址在不同角色下本来就该有不同的正确结果：
// 学生进管理页是 403，管理员进画像是空态。所以期望表按 UI_ACCOUNT 切换，
// 而不是拿一张表套所有账号——那样只会把「正确的 403」判成缺陷。
const ADMIN_PAGES = [
  // 画像的「无档案」与「加载失败」共用 .state-block 骨架（§4.5 统一承载），
  // 只判元素存在会把加载失败也判成通过。这里按正文区分：必须出现无档案说明，且不得出现错误标题。
  {
    path: '/student/portrait', name: '画像', expect: 'empty',
    anchors: ['.state-block'],
    mustContain: ['没有个人画像'],
    mustNotContain: ['画像没能加载出来'],
    reason: '管理员账号不对应学生档案'
  },
  { path: '/student/graph', name: '图谱', expect: 'page', anchors: ['.graph-page'] },
  // 管理员没有自己的学号，推荐按「数据范围内第一个可见学生」出数（与图谱页同一套解析）；
  // 只有连一个可见学生都没有时才落到空态
  { path: '/student/recommend', name: '推荐', expect: 'page', anchors: ['.rec-section'] },
  { path: '/student/ai', name: 'AI 助手', expect: 'page', anchors: ['.ai-chat'] },
  { path: '/admin/students', name: '学生管理', expect: 'page', anchors: ['.el-table'] },
  // 预警中心的空态与表格互斥（v-else-if !rows.length 走 state-block，v-else 才是表格）：
  // 接口 total 为 0 时正确结果就是空态。两者都算正常形态，错误态单独排除。
  {
    path: '/admin/warnings', name: '预警中心', expect: 'page',
    anchors: ['.el-table, .state-block'],
    forbidSelectors: ['.note-line.danger']
  },
  { path: '/admin/users', name: '用户权限', expect: 'page', anchors: ['.perm-list'] },
  { path: '/admin/data', name: '湖仓数据', expect: 'page', anchors: ['.stat-strip'] },
  { path: '/admin/audit', name: '写入审计', expect: 'page', anchors: ['.kpi-row'] },
  { path: '/admin/settings', name: '系统设置', expect: 'page', anchors: ['.settings-grid'] },
  // 以下三页是第二十一轮新增：场景与跨场景、企业项目协作网络、医院排班冲突检测。
  // 空态与正常态共用 .panel/.state-block 骨架，两者都算通过——
  // 判据是「页面能打开且没有运行时报错」，不是「必须有数据」。
  { path: '/admin/scenes', name: '场景与跨场景', expect: 'page', anchors: ['.scenes-page'] },
  /* 这两页带 page 键（collab / conflict），只在企业 / 医院场景的 ui.nav 里启用。
   * 当前是 campus 场景，被路由层场景守卫拦到 403 是**正确行为**——
   * 判据应当是「要么正常渲染、要么明确告知场景不提供」，不是「必须渲染」。
   * 把它写成 expect:'page' 会让门禁要求「所有场景都能进所有页」，那才是缺陷。 */
  { path: '/enterprise/collab', name: '项目协作网络', expect: 'page-or-denied', anchors: ['.collab-page'] },
  { path: '/hospital/conflict', name: '排班冲突检测', expect: 'page-or-denied', anchors: ['.conflict-page'] },
  { path: '/screen', name: '数据大屏', expect: 'page', anchors: ['.s-body'] }
]

// 学生：管理页全部应落到无权访问页；学生端四页可见，画像应是有内容的档案
const STUDENT_PAGES = [
  { path: '/student/portrait', name: '画像', expect: 'page', anchors: ['.archive-head', '.stat-strip'] },
  { path: '/student/graph', name: '图谱', expect: 'page', anchors: ['.graph-page'] },
  { path: '/student/recommend', name: '推荐', expect: 'page', anchors: ['.rec-section'] },
  { path: '/student/ai', name: 'AI 助手', expect: 'page', anchors: ['.ai-chat'] },
  { path: '/admin/students', name: '学生管理', expect: 'denied' },
  { path: '/admin/warnings', name: '预警中心', expect: 'denied' },
  { path: '/admin/users', name: '用户权限', expect: 'denied' },
  { path: '/admin/data', name: '湖仓数据', expect: 'denied' },
  { path: '/admin/audit', name: '写入审计', expect: 'denied' },
  { path: '/admin/settings', name: '系统设置', expect: 'denied' },
  { path: '/admin/scenes', name: '场景与跨场景', expect: 'denied' },
  /* 行业专属页：学生既没有角色也没有场景，两种拦截都算正确。 */
  { path: '/enterprise/collab', name: '项目协作网络', expect: 'denied' },
  { path: '/hospital/conflict', name: '排班冲突检测', expect: 'denied' },
  { path: '/screen', name: '数据大屏', expect: 'page', anchors: ['.s-body'] }
]

// 用账号名判断视角：UI_ACCOUNT 就是登录账号，学生账号是纯数字学号
const isStudentView = /^\d{6,}$/.test(ACCOUNT)
const PAGES = isStudentView ? STUDENT_PAGES : ADMIN_PAGES

// 这些运行时噪音不算缺陷：后端未启动时的接口失败由演示横幅承担说明责任
const IGNORE = [
  /favicon/i,
  /ResizeObserver loop/i,
  /Failed to load resource/i,
  /WebSocket/i,
  /ERR_CONNECTION_REFUSED/i,
  /net::ERR/i,
  /status of 4\d\d/i,
  /status of 5\d\d/i,
  // 路由守卫拒绝访问时打印所需角色，属于预期日志，不是缺陷
  /\[auth\] 访问被拒/,
  // 画像/推荐等页面对未就绪数据的提示，属于预期路径。
  // 非学生账号的 /users/me 返回 40002「学生不存在」时，组件会渲染业务空态，
  // 控制台 warn 是诊断信息，不是渲染失败。
  /\[portrait\] 加载失败 code=(?:-1|40002)/,
  // 60004「画像还在生成」是正常等待而不是故障：RecommendView 对它有独立提示
  // （「推荐还在生成，稍后刷新即可」）与各区块空态，控制台那行是诊断信息。
  // 不把它列进来，等于要求「批处理还没跑过的环境」必须判红——那是拿数据就绪度当缺陷。
  /\[recommend\] 加载失败 code=(?:-1|40002|60004)/,
  /\[graph\] 查询失败 code=(?:-1|40002)/,
  // 湖仓数据页（DataView）的加载失败同样是诊断信息。
  // 这一条尤其要注意：它的异步请求可能在切页之后才失败，
  // 于是警告被记到了**下一个页面**的控制台上——
  // 实测「系统设置」页那条 [data] 加载失败就是湖仓数据页留下的。
  // 按页面归属去判会误伤，按来源标签放行才对。
  /\[data\] 加载失败 code=(?:-1|40002|60004)/,
  // WebGL 在软件渲染下的性能告警：GPU stall due to ReadPixels / GL Driver Message。
  // 这是渲染后端能力差异，不是页面逻辑错误。逐页门禁只看「页面有没有运行时报错」，
  // 3D 交互的收敛判定由 check-starmap-ui.mjs 用完整 chrome 单独承担，不在这里放宽。
  /GPU stall due to ReadPixels/i,
  /GL Driver Message/i
]

const problems = []
const results = []

function watch(page) {
  const bag = []
  page.on('console', (m) => {
    if (m.type() !== 'error' && m.type() !== 'warning') return
    const t = m.text()
    if (IGNORE.some((re) => re.test(t))) return
    bag.push(m.type() + ': ' + t)
  })
  page.on('pageerror', (e) => bag.push('pageerror: ' + e.message))
  return bag
}

async function login(page, account, password) {
  await page.goto(url('/login'), { waitUntil: 'domcontentloaded' })
  // 等表单真正可填（星尘 canvas 与字体加载完成前，输入框可能还没挂上）
  await page.waitForSelector('input[placeholder*="学号"], input[placeholder*="工号"]', { timeout: READY_TIMEOUT })
  await page.fill('input[placeholder*="学号"], input[placeholder*="工号"]', account)
  await page.fill('input[type="password"]', password)
  await page.click('button:has-text("登录")')
  // 登录成功的判据是离开登录页：路由跳走即成功，不必猜跳转耗时
  await page.waitForURL((u) => !/#\/login/.test(String(u)), { timeout: READY_TIMEOUT })
}

const exe = process.env.UI_CHROMIUM || resolveFullChromium()
const browser = await chromium.launch(exe ? { executablePath: exe } : {})

// ===== 管理员：各页都应可见（画像为空态） =====
const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 })
const page = await ctx.newPage()

const loginErrors = watch(page)
await page.goto(url('/login'), { waitUntil: 'domcontentloaded' })
await page.waitForSelector('.login-grid', { timeout: READY_TIMEOUT })
await page.screenshot({ path: join(shotDir, '00-login.png'), fullPage: false })

// 登录页不得出现任何演示账号提示
const loginText = await page.locator('body').innerText()
for (const bad of ['演示账号', '一键填充', 'student123', 'admin123']) {
  if (loginText.includes(bad)) problems.push('登录页出现演示凭证相关文案：' + bad)
}

await login(page, ACCOUNT, PASSWORD)
if (loginErrors.length) problems.push('登录页控制台：' + loginErrors.join(' | '))
await page.screenshot({ path: join(shotDir, '01-after-login.png'), fullPage: false })

let i = 2
for (const p of PAGES) {
  const bag = watch(page)
  try {
    await page.goto(url(p.path), { waitUntil: 'domcontentloaded' })
    await waitPageReady(page, p)
    const shot = String(i).padStart(2, '0') + '-' + p.name + '.png'
    const shotPath = join(shotDir, shot)
    await page.screenshot({ path: shotPath, fullPage: false })
    /* 视觉回归：与基线比字节。
     *
     * 为什么用字节而不是像素差：本项目不引额外图像依赖（门禁要能零 node_modules 跑），
     * 而「同一份数据、同一套样式」重跑出的 PNG 本该完全一致。
     * 不一致有两种可能：① 数据变了（接口返回的数值/时间戳不同）② 样式回归。
     * 前者是常态，所以**默认不判失败，只记 warning**；
     * 需要严格视觉门禁时用 UI_BASELINE_STRICT=1，那时不一致才 FAIL。
     * 基线在首次运行时自动建立（.ui-shots/baseline/），更新基线用 UI_BASELINE_UPDATE=1。 */
    if (process.env.UI_BASELINE_UPDATE === '1') {
      mkdirSync(baselineDir, { recursive: true })
      copyFileSync(shotPath, join(baselineDir, shot))
    } else {
      const basePath = join(baselineDir, shot)
      if (!existsSync(basePath)) {
        mkdirSync(baselineDir, { recursive: true })
        copyFileSync(shotPath, basePath)
      } else if (!buffersEqual(readFileSync(basePath), readFileSync(shotPath))) {
        const msg = p.name + ' 与基线截图不一致（数据变化属正常，样式回归才是缺陷）'
        if (process.env.UI_BASELINE_STRICT === '1') problems.push(msg)
        else baselineDiffs.push(msg)
      }
    }

    // 角色无权限时应当落在无权访问页，而不是半渲染的目标页
    const denied = (await page.locator('.forbidden').count()) > 0
    if (p.expect === 'denied') {
      if (!denied) problems.push(p.name + ' 应以无权访问结束，实际渲染了页面')
    } else if (p.expect === 'page-or-denied') {
      /* 两态都合法：渲染了页面就查关键元素；落到 403 说明当前场景不提供这一页。
       * 只有「既没渲染、也不是 403」才算失败。 */
      if (!denied) {
        const missing = []
        for (const sel of p.anchors) {
          if ((await page.locator(sel).count()) === 0) missing.push(sel)
        }
        if (missing.length) problems.push(p.name + ' 缺少关键元素：' + missing.join(', '))
      }
    } else if (denied) {
      problems.push(p.name + ' 出现无权访问页（' + (p.reason || '当前角色应可见') + '）')
    } else {
      const missing = []
      for (const sel of p.anchors) {
        if ((await page.locator(sel).count()) === 0) missing.push(sel)
      }
      if (missing.length) problems.push(p.name + ' 缺少关键元素：' + missing.join(', '))
      // 出现即判失败的元素：错误态容器。空态与错误态在视觉上都是 .state-block，
      // 只有容器类名与文案能区分，所以这两条判据必须一起看。
      for (const sel of p.forbidSelectors || []) {
        if ((await page.locator(sel).count()) > 0) problems.push(p.name + ' 出现了不该出现的元素：' + sel)
      }
      const bodyText = await page.locator('body').innerText()
      for (const word of p.mustContain || []) {
        if (!bodyText.includes(word)) problems.push(p.name + ' 缺少应有文案「' + word + '」')
      }
      for (const word of p.mustNotContain || []) {
        if (bodyText.includes(word)) problems.push(p.name + ' 出现了不该有的文案「' + word + '」')
      }
      // 界面文案不得出现内部编号（ADR/Q/§/状态机枚举）
      const text = bodyText
      const leak = text.match(/ADR-\d+|确认\s*Q-|§\d|状态机\s*[A-Z]/)
      if (leak) problems.push(p.name + ' 界面出现内部编号：' + leak[0])
    }

    results.push({ page: p.name, shot, console: bag.length })
    if (bag.length) problems.push(p.name + ' 控制台：' + bag.slice(0, 3).join(' | '))
  } catch (e) {
    problems.push(p.name + ' 打开失败：' + e.message)
  }
  i++
}

// 交互抽查：图谱页拖拽与滚轮不报错
try {
  const bag = watch(page)
  await page.goto(url('/student/graph'), { waitUntil: 'domcontentloaded' })
  await waitPageReady(page, { expect: 'page', anchors: ['.graph-page'] })
  // 星图首帧要等布局算完才有节点：等标签层出第一个节点，而不是猜一个时长
  await page.waitForSelector('.sm-label', { timeout: READY_TIMEOUT }).catch(() => {})
  const box = await page.locator('.graph-page').boundingBox()
  if (box) {
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2)
    await page.mouse.down()
    await page.mouse.move(box.x + box.width / 2 + 120, box.y + box.height / 2 + 60, { steps: 10 })
    await page.mouse.up()
    await page.mouse.wheel(0, -240)
    // 拖拽/缩放后的取样点：等两帧渲染完成即可，不需要猜时长（这是截图时机，不是判据）
    await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))))
    await page.screenshot({ path: join(shotDir, '99-graph-interact.png') })
  }
  if (bag.length) problems.push('图谱交互：' + bag.slice(0, 3).join(' | '))
} catch (e) {
  problems.push('图谱交互抽查失败：' + e.message)
}
await ctx.close()

// ===== 学生：管理页应被角色门禁挡下 =====
// 学生补跑段只在显式给了学生账号与口令时才跑。
// 拿 admin 的口令去登学生账号必然失败，届时页面停在登录页，
// 会被误判成「角色门禁失效」——那是脚本自己的错，不是产品的。
const studentAccount = process.env.UI_STUDENT_ACCOUNT || ''
const studentPassword = process.env.UI_STUDENT_PASSWORD || ''
if (studentAccount && studentPassword) {
  const sctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const spage = await sctx.newPage()
  await login(spage, studentAccount, studentPassword)
  for (const d of STUDENT_PAGES.filter((p) => p.expect === 'denied')) {
    try {
      await spage.goto(url(d.path), { waitUntil: 'domcontentloaded' })
      await waitPageReady(spage, { expect: 'denied' })
      const denied = (await spage.locator('.forbidden').count()) > 0
      if (!denied) problems.push(d.name + '：未落到无权访问页（角色门禁失效）')
      const text = await spage.locator('body').innerText()
      if (/ADMIN|COURSE|COUNSELOR|TEACHER/.test(text)) {
        problems.push(d.name + '：无权访问页出现角色枚举')
      }
    } catch (e) {
      problems.push(d.name + ' 打开失败：' + e.message)
    }
  }
  await spage.screenshot({ path: join(shotDir, '98-student-denied.png') })
  await sctx.close()
}

await browser.close()

console.log('[界面实走] 账号 ' + ACCOUNT + '（' + (isStudentView ? '学生' : '管理') + '视角），共检查 ' + results.length + ' 个页面，截图目录 .ui-shots/')
for (const r of results) console.log('  ' + r.shot + '  控制台 ' + r.console + ' 条')
if (problems.length) {
  problems.forEach((p) => console.error('  FAIL ' + p))
  process.exit(1)
}
console.log('[界面实走] 全部通过')
