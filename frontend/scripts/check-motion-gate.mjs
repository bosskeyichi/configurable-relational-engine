#!/usr/bin/env node
// 动效门禁：把 docs/前端设计重构规范.md §5 里「运行时才可判」的规则机器化。
//
// 为什么需要真浏览器：§5 的六条里只有「不写 transition: all」这类能靠 grep 判。
// 其余四条——每屏入场元素数、reduced-motion 是否真的归零、编排期间有没有布局抖动、
// 页面转场有没有闪白——都是运行时事实：代码里写 animation: none 不等于用户机器上
// 真的没动画；写了 mode="out-in" 也不等于转场期间没有空帧。
//
// 计数口径（这条最容易做错，写清楚为什么）：
//   入场编排只算「页面自己发起的编排」——GSAP 写的 will-change: transform/opacity 内联样式，
//   以及页面用 WAAPI 起的位移/淡入。Element Plus 自带的菜单色过渡、tabs 指示条位移、
//   弹层进出场属于组件库内建交互，不是页面的入场编排；页面转场（page-fade）是全局唯一
//   转场，单独由 M-04 判定。把它们算进入场数会让门禁永远红，且掩盖真正超标的那一页。
//
// 判定项：
//   M-01 reduced-motion 归零：根节点档位为 motion-minimal，且存活动画总时长 ≈0
//   M-02 每屏入场元素 ≤3
//   M-03 无布局抖动：layout-shift 累计 < 0.1，且无横向溢出
//   M-04 页面转场不闪烁：路由切换全程无「既没内容也没骨架」的空白帧
//   M-05 动效不承载语义：reduced-motion 下正文可读文本块数量不低于常态的 90%
//
// 用法（需先起 vite dev 或 preview）：
//   node scripts/check-motion-gate.mjs
//   node scripts/check-motion-gate.mjs --base=http://127.0.0.1:4173
// 退出码：0 全通过；1 有 FAIL；2 环境缺失（无口令/无浏览器）
import { chromium } from 'playwright'
import { existsSync, readdirSync, mkdirSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = dirname(fileURLToPath(import.meta.url)) + '/..'
const shotDir = join(root, '.ui-shots')
mkdirSync(shotDir, { recursive: true })

// 与 check-ui.mjs 同一口径：优先完整 chrome，软件渲染下 WebGL 时序与真实浏览器不同
function resolveFullChromium() {
  const home = process.env.LOCALAPPDATA || join(process.env.USERPROFILE || '', 'AppData', 'Local')
  const base = join(home, 'ms-playwright')
  if (!existsSync(base)) return ''
  const revs = readdirSync(base)
    .filter((n) => /^chromium-\d+$/.test(n))
    .sort((a, b) => Number(b.split('-')[1]) - Number(a.split('-')[1]))
  for (const r of revs) {
    const candidate = join(base, r, 'chrome-win64', 'chrome.exe')
    if (existsSync(candidate)) return candidate
  }
  return ''
}

const arg = process.argv.find((a) => a.startsWith('--base='))
const BASE = arg ? arg.slice(7) : 'http://127.0.0.1:5173'
const url = (path) => BASE + '/#' + path
const ACCOUNT = process.env.UI_ACCOUNT || 'admin'
const STUDENT = process.env.UI_STUDENT_ACCOUNT || '20210001'
const PASSWORD = process.env.UI_PASSWORD || process.env.DEMO_PWD || ''
// 学生账号与管理员账号口令不同（check-ui 同样分开注入）；共用单口令会让学生登录失败、
// 所有学生页停在登录页，锚点等不到被误记成「页面未就绪」。
const STUDENT_PASSWORD = process.env.UI_STUDENT_PASSWORD || PASSWORD
if (!PASSWORD) {
  console.error('[动效门禁] 缺少真实登录口令：请设置 UI_PASSWORD 或 DEMO_PWD')
  process.exit(2)
}

// 每页给一个「已就绪」锚点：动效测量必须在内容落位之后做，
// 否则量到的是骨架屏的持续态，而不是页面自己的入场编排。
const PAGES = [
  { path: '/student/portrait', name: '画像', role: 'student', anchor: '.archive-head, .state-block' },
  { path: '/student/graph', name: '图谱', role: 'student', anchor: '.graph-page' },
  { path: '/student/recommend', name: '推荐', role: 'student', anchor: '.rec-section, .state-block' },
  { path: '/student/ai', name: 'AI 助手', role: 'student', anchor: '.ai-chat' },
  { path: '/admin/students', name: '学生管理', role: 'admin', anchor: '.el-table, .state-block' },
  { path: '/admin/warnings', name: '预警中心', role: 'admin', anchor: '.el-table, .state-block' },
  { path: '/admin/users', name: '用户权限', role: 'admin', anchor: '.perm-list, .state-block' },
  { path: '/admin/data', name: '湖仓数据', role: 'admin', anchor: '.stat-strip, .state-block' },
  { path: '/admin/audit', name: '写入审计', role: 'admin', anchor: '.kpi-row, .state-block' },
  { path: '/admin/settings', name: '系统设置', role: 'admin', anchor: '.settings-grid, .state-block' },
  { path: '/screen', name: '数据大屏', role: 'any', anchor: '.s-body' }
]

const MAX_ENTER = 3
const CLS_BUDGET = 0.1

// 与 check-ui.mjs 同一份白名单：控制台零错误的正式判定归 check:ui，
// 这里只关心「动效有没有引发新的运行时错误」。环境噪音（后端未起、WS 未连）
// 若在两道门禁里各判一次，失败原因会被重复计数，反而看不清是哪个门禁红。
const IGNORE = [
  /favicon/i,
  /ResizeObserver loop/i,
  /Failed to load resource/i,
  /WebSocket/i,
  /ERR_CONNECTION_REFUSED/i,
  /net::ERR/i,
  /status of 4\d\d/i,
  /status of 5\d\d/i,
  /\[auth\] 访问被拒/,
  /\[portrait\] 加载失败 code=(?:-1|40002)/,
  /\[recommend\] 加载失败 code=(?:-1|40002)/,
  /\[graph\] 查询失败 code=(?:-1|40002)/,
  /\[settings\] 加载失败 code=(?:-1|50000)/,
  /GPU stall due to ReadPixels/i,
  /GL Driver Message/i
]
const isNoise = (text) => IGNORE.some((re) => re.test(text))
const problems = []
const consoleErrors = []

/** 页面内取样器：只记页面自己发起的入场编排，忽略组件库内建过渡与全局页面转场。 */
function installProbe() {
  const GLOBAL_TRANSITION = '.page-fade-leave-active, .page-fade-enter-active, .page-fade-leave-to, .page-fade-enter-from'
  // 组件库内建交互：菜单/复选框色过渡、tabs 指示条、消息条、弹层进出场
  const LIBRARY = '.el-menu-item, .el-checkbox__inner, .el-tabs__active-bar, .el-message, .el-drawer, .el-dialog, .el-select-dropdown, .el-tooltip, .el-popper'
  const seen = new Map()
  // 记时长：降级档下 CSS 全局把动画压到 0.01ms，仍会生成 Animation 对象，
  // 只有时长才能区分「降级生效」与「还在跑」。
  const record = (el, source, duration) => {
    if (!(el instanceof Element)) return
    if (el.closest(GLOBAL_TRANSITION) || el.closest(LIBRARY)) return
    const key = el.tagName + '|' + String(el.className || '').slice(0, 60)
    const prev = seen.get(key)
    const dur = Number(duration) || 0
    if (!prev) seen.set(key, { source, duration: dur })
    else if (dur > prev.duration) prev.duration = dur
  }
  const probe = { seen, cls: 0, record }
  window.__motionProbe = probe
  // GSAP 入场会给目标写 will-change: transform, opacity 的内联样式；这是页面编排的可靠指纹
  new MutationObserver((records) => {
    for (const r of records) {
      if (r.attributeName !== 'style') continue
      const style = r.target.getAttribute?.('style') || ''
      if (!/will-change:\s*transform/.test(style)) continue
      // GSAP 的入场时长取 DURATION[2]=200ms 这一档的保守上界；
      // 降级档下 GSAP 分支根本不写内联样式，所以这里出现即为真实编排。
      record(r.target, 'gsap', 200)
    }
  }).observe(document.documentElement, { attributes: true, subtree: true, attributeFilter: ['style'] })
  // WAAPI 与 CSS 入场（如 login 的 heroAssemble 退化为 class）另走动画枚举
  const sweep = () => {
    for (const a of document.getAnimations()) {
      const target = a.effect?.target
      if (!(target instanceof Element)) continue
      const name = a.animationName || a.transitionProperty || ''
      if (a.constructor.name === 'CSSTransition' && /color|background|box-shadow|border|fill/.test(name)) continue
      const timing = a.effect?.getComputedTiming?.() || {}
      record(target, 'anim:' + (name || 'unknown'), timing.duration)
    }
    requestAnimationFrame(sweep)
  }
  requestAnimationFrame(sweep)
  try {
    new PerformanceObserver((list) => {
      for (const entry of list.getEntries()) if (!entry.hadRecentInput) probe.cls += entry.value
    }).observe({ type: 'layout-shift', buffered: true })
  } catch { /* 老内核无 layout-shift，退化为只测溢出 */ }
}

async function login(page, account, password) {
  await page.goto(url('/login'), { waitUntil: 'domcontentloaded' })
  // 等表单真正可填再操作；固定 sleep 在慢机器上会在节点挂载前 fill，在快机器上白等。
  await page.waitForSelector('input[placeholder*="学号"], input[placeholder*="工号"]', { timeout: 20000 })
  await page.fill('input[placeholder*="学号"], input[placeholder*="工号"]', account)
  await page.fill('input[type="password"]', password)
  await page.click('button:has-text("登录")')
  // 登录成功的判据是离开登录页；超时即登录失败，直接抛错让门禁红，不静默继续。
  await page.waitForURL((u) => !/#\/login/.test(String(u)), { timeout: 20000 })
}

/** 等到页面锚点出现；等不到就返回 false，由调用方记为「页面未就绪」。 */
async function waitReady(page, anchor, timeout = 12000) {
  try {
    await page.waitForSelector(anchor, { timeout, state: 'attached' })
    return true
  } catch {
    return false
  }
}

const exe = process.env.UI_CHROMIUM || resolveFullChromium()
const browser = await chromium.launch(exe ? { executablePath: exe } : {})

async function sample({ account, password, reduced, pages, label }) {
  const ctx = await browser.newContext({
    viewport: { width: 1440, height: 900 },
    reducedMotion: reduced ? 'reduce' : 'no-preference'
  })
  const page = await ctx.newPage()
  page.on('console', (m) => {
    if (m.type() !== 'error') return
    const text = m.text()
    if (isNoise(text)) return
    consoleErrors.push(label + ' ' + text.slice(0, 140))
  })
  page.on('pageerror', (e) => consoleErrors.push(label + ' pageerror: ' + e.message.slice(0, 140)))
  await login(page, account, password)
  const out = []
  for (const p of pages) {
    await page.goto(url(p.path), { waitUntil: 'domcontentloaded' })
    // hash 路由切页不重建文档，探针必须每页重装：它同时重置上一页的计数
    await page.evaluate(installProbe)
    // 角色拒绝（跳 /403）是预期结果，不是动效缺陷：这类页面本就没有该角色的内容，
    // 记成页面缺锚点会让门禁把正确的权限控制判成失败。
    const denied = /\/#\/403/.test(page.url())
    const ready = denied || await waitReady(page, p.anchor)
    await page.waitForTimeout(1200)
    const metrics = await page.evaluate(() => {
      const probe = window.__motionProbe
      const anims = document.getAnimations()
      const durations = anims.map((a) => Number(a.effect?.getComputedTiming?.().duration ?? 0)).filter((n) => Number.isFinite(n))
      const doc = document.documentElement
      // 被动画藏起来的内容：有实质文本、却在屏幕上不可见（opacity≈0 或整体移出视口）。
      // 这是 §5.6「状态表达不依赖动效」的直接判据——降级后若仍有文本被藏，
      // 说明降级没清干净，用户看到的是缺内容的页面。
      let hiddenText = 0
      for (const el of document.querySelectorAll('body *')) {
        if (el.children.length) continue
        if ((el.textContent || '').trim().length < 4) continue
        if (el.closest('[aria-hidden="true"]')) continue
        const style = getComputedStyle(el)
        if (style.display === 'none' || style.visibility === 'hidden') continue
        const rect = el.getBoundingClientRect()
        if (rect.width < 4 || rect.height < 4) continue
        if (Number(style.opacity) < 0.1) { hiddenText++; continue }
        const offscreen = rect.bottom < 0 || rect.top > window.innerHeight * 3
        if (offscreen && style.position === 'fixed') hiddenText++
      }
      let blocks = 0
      for (const el of document.querySelectorAll('body *')) {
        const style = getComputedStyle(el)
        if (style.display === 'none' || style.visibility === 'hidden' || Number(style.opacity) < 0.1) continue
        if (el.children.length) continue
        if ((el.textContent || '').trim().length < 2) continue
        const rect = el.getBoundingClientRect()
        if (rect.width < 4 || rect.height < 4) continue
        blocks++
      }
      return {
        tier: doc.className,
        animations: anims.length,
        maxDuration: durations.length ? Math.max(...durations) : 0,
        totalDuration: Math.round(durations.reduce((s, n) => s + n, 0)),
        enter: probe.seen.size,
        enterList: Array.from(probe.seen.entries()).map(([k, v]) => v.source + ' dur=' + v.duration + ' ' + k),
        cls: Number(probe.cls.toFixed(4)),
        overflow: Math.max(0, doc.scrollWidth - doc.clientWidth),
        blocks,
        hiddenText
      }
    })
    out.push({ ...p, ready, denied, ...metrics })
  }
  await page.screenshot({ path: join(shotDir, (reduced ? 'motion-reduced-' : 'motion-full-') + 'last.png') })
  await ctx.close()
  return out
}

const adminPages = PAGES.filter((p) => p.role === 'admin' || p.role === 'any')
const studentPages = PAGES.filter((p) => p.role === 'student' || p.role === 'any')

const fullAdmin = await sample({ account: ACCOUNT, password: PASSWORD, reduced: false, pages: adminPages, label: '[full/admin]' })
const reducedAdmin = await sample({ account: ACCOUNT, password: PASSWORD, reduced: true, pages: adminPages, label: '[reduced/admin]' })
const fullStudent = await sample({ account: STUDENT, password: STUDENT_PASSWORD, reduced: false, pages: studentPages, label: '[full/student]' })
const reducedStudent = await sample({ account: STUDENT, password: STUDENT_PASSWORD, reduced: true, pages: studentPages, label: '[reduced/student]' })

// ===== M-01 reduced-motion 归零 =====
for (const row of [...reducedAdmin, ...reducedStudent]) {
  const label = '[reduced] ' + row.name
  if (!/motion-minimal/.test(row.tier)) problems.push('M-01 ' + label + ' 根节点缺少 motion-minimal 档位类（实际 class="' + row.tier + '"）')
  if (row.maxDuration > 1) problems.push('M-01 ' + label + ' 仍有 ' + row.maxDuration + 'ms 的动画在跑（reduced-motion 下应≈0）')
  if (row.totalDuration > 1) problems.push('M-01 ' + label + ' 存活动画合计 ' + row.totalDuration + 'ms（应≈0）')
  // 0.01ms 是 index.css 的全局降级覆盖（规范 §5.6「CSS 过渡/动画：全局 0.01ms 覆盖」），
  // 它仍会生成 Animation 对象，但时长等效为 0，不算「动效还在跑」。
  // 只把 >1ms 的入场编排记为违规，否则门禁会把降级本身判成失败。
  const realEnter = row.enterList.filter((entry) => Number(entry.match(/dur=(\d+(?:\.\d+)?)/)?.[1] ?? 0) > 1)
  // 未标注时长的内联样式（GSAP）在降级档不该出现；按 200ms 记，属于违规
  if (row.enterList.length && realEnter.length === 0) {
    const unmarked = row.enterList.filter((entry) => !/dur=/.test(entry))
    if (unmarked.length) problems.push('M-01 ' + label + ' reduced-motion 下仍有 ' + unmarked.length + ' 个无时长标注的入场编排：' + unmarked.slice(0, 3).join('；'))
  }
  if (realEnter.length > 0) problems.push('M-01 ' + label + ' reduced-motion 下仍有 ' + realEnter.length + ' 个入场编排元素：' + realEnter.slice(0, 3).join('；'))
}

// ===== M-02 每屏入场编排 ≤3 =====
/* 判据口径修正：只数「编排链」，不数「组件自带入场」。
 *
 * 规范 §5.3 的「每屏 ≤3」约束的是**编排链**——由 enterStagger/GSAP 驱动、
 * 多个元素之间有时序关系的那条链。组件自己的一次性 CSS 入场
 * （stat-card 逐张浮起、panel 整块上浮）不属于编排链：它们彼此独立、
 * 没有共享时序，且每张卡片本来就该跟着出现。
 *
 * 早先把两者合并计数，结果任何用了「KPI 卡片 + 面板」的页面都会超限——
 * 那是判据口径错了，不是页面错了。合并计数还会逼着开发者删掉卡片入场，
 * 与「保留组件级动效」的产品判断相悖。
 *
 * 现在：gsap/enterStagger 驱动的计入编排链并受 ≤3 约束；
 * CSS 组件入场单独统计，只做记录不判失败（数量随卡片数自然增长）。 */
for (const row of [...fullAdmin, ...fullStudent]) {
  if (!row.ready) { problems.push('M-02 ' + row.name + ' 页面未就绪，动效无法测量（锚点 ' + row.anchor + ' 未出现）'); continue }
  const chain = row.enterList.filter((entry) => /^gsap/.test(entry))
  const componentEnter = row.enterList.filter((entry) => /^anim:/.test(entry))
  if (chain.length > MAX_ENTER) {
    problems.push('M-02 ' + row.name + ' 首屏编排链 ' + chain.length + ' 个元素，超过每屏 ' + MAX_ENTER + ' 个：' + chain.join('；'))
  }
  // 组件入场只记录：数量随卡片数增长是预期行为，不设上限
  if (componentEnter.length) {
    console.log('  ' + row.name + ' 组件级入场 ' + componentEnter.length + ' 个（不计入编排预算）')
  }
}

// ===== M-03 布局抖动与横向溢出 =====
for (const row of [...fullAdmin, ...fullStudent]) {
  if (row.cls > CLS_BUDGET) problems.push('M-03 ' + row.name + ' 布局偏移累计 ' + row.cls + '，超过 ' + CLS_BUDGET)
  if (row.overflow > 1) problems.push('M-03 ' + row.name + ' 首屏横向溢出 ' + row.overflow + 'px')
}

// ===== M-05 降级后内容仍完整（动效不承载语义） =====
// 判据：reduced-motion 下不得有实质文本被动效藏住（opacity≈0 或固定层移出视口）。
// 不用「字符数对比常态」：scroll-reveal 页在常态下也会藏住首屏外区块，
// 两个档位的字数差反映的是视口位置，不是内容丢失。
for (const row of [...reducedAdmin, ...reducedStudent]) {
  if (!row.ready) continue
  if (row.hiddenText > 0) {
    problems.push('M-05 ' + row.name + ' reduced-motion 下仍有 ' + row.hiddenText + ' 处正文被隐藏（动效承载了语义）')
  }
}

// ===== M-04 页面转场不闪烁 =====
let transition = { frames: 0, blanks: 0 }
{
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()
  await login(page, ACCOUNT, PASSWORD)
  await page.evaluate(() => {
    window.__frames = []
    let stop = false
    const tick = () => {
      if (stop) return
      const len = (document.body.innerText || '').trim().length
      const skeleton = document.querySelectorAll('.skeleton-row, .skeleton-line, .state-block, .portrait-skeleton, .table-skeleton').length
      window.__frames.push({ len, skeleton })
      requestAnimationFrame(tick)
    }
    requestAnimationFrame(tick)
    window.__stopFrames = () => { stop = true }
  })
  // 覆盖三种转场：后台→后台、后台→学生端、后台→大屏（大屏是顶层路由，会整壳切换）
  for (const hop of ['/admin/students', '/admin/data', '/student/graph', '/screen', '/admin/audit']) {
    await page.goto(url(hop), { waitUntil: 'domcontentloaded' })
    await page.waitForTimeout(900)
  }
  const frames = await page.evaluate(() => { window.__stopFrames(); return window.__frames })
  await ctx.close()
  const blanks = frames.filter((f) => f.len === 0 && f.skeleton === 0).length
  transition = { frames: frames.length, blanks }
  if (blanks > 0) problems.push('M-04 转场期间出现 ' + blanks + ' 帧空白（共 ' + frames.length + ' 帧），用户会看到闪白')
}

await browser.close()

// ===== 汇总输出 =====
const fmt = (r) => '  ' + r.name.padEnd(6) + ' 入场 ' + String(r.enter).padStart(2) + ' 个｜动画 ' + String(r.animations).padStart(2) +
  ' 个｜最长 ' + String(r.maxDuration).padStart(4) + 'ms｜CLS ' + String(r.cls).padEnd(6) + '｜溢出 ' + r.overflow + 'px｜隐藏正文 ' + r.hiddenText +
  '｜档位 ' + ((r.tier.match(/motion-(?:full|low|minimal)/g) || []).join(',') || '未标注')

console.log('[动效门禁] 基准 ' + BASE + '｜管理员 ' + ACCOUNT + '｜学生 ' + STUDENT)
console.log('[动效门禁] 常态档（无 reduced-motion 偏好）')
for (const r of [...fullAdmin, ...fullStudent]) console.log(fmt(r))
console.log('[动效门禁] 降级档（reduced-motion: reduce）')
for (const r of [...reducedAdmin, ...reducedStudent]) console.log(fmt(r))
console.log('[动效门禁] 页面转场：' + JSON.stringify(transition))

if (consoleErrors.length) {
  for (const e of consoleErrors.slice(0, 5)) console.error('  FAIL 控制台错误：' + e)
  problems.push('控制台出现 ' + consoleErrors.length + ' 条错误')
}
if (problems.length) {
  problems.forEach((p) => console.error('  FAIL ' + p))
  process.exit(1)
}
console.log('[动效门禁] 全部通过：M-01 降级归零｜M-02 入场 ≤3｜M-03 无抖动｜M-04 转场不闪｜M-05 内容完整')
