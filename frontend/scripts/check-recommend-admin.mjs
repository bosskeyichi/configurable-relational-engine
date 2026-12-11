#!/usr/bin/env node
// 推荐页管理员视角的行为回归：课程与社团照常出数，同学区块单独给空态。
//
// 为什么单独成脚本：这是阶段 1 出口门禁的失败项，静态检查抓不到
// 「三条请求共用 try，一条失败清空全部」这类行为缺陷；而 check-ui.mjs
// 要整套后端（auth/user/gateway/postgres）才能跑，回归时成本过高。
// 这里只把该场景隔离出来：拦截接口、按后端实测响应给定数据，
// 在真实浏览器里渲染一遍再断言形态，不依赖任何后端进程。
//
// 用法（需先起 vite dev 或 preview）：
//   node scripts/check-recommend-admin.mjs --base=http://127.0.0.1:5173
import { chromium } from 'playwright'
import { mkdirSync, readdirSync, existsSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = dirname(fileURLToPath(import.meta.url)) + '/..'
const shotDir = join(root, '.ui-shots')
mkdirSync(shotDir, { recursive: true })

const arg = process.argv.find((a) => a.startsWith('--base='))
const BASE = arg ? arg.slice(7) : 'http://127.0.0.1:5173'

// 与 check-ui.mjs 同一套解析：优先用完整 chrome，软件渲染下的 WebGL 告警会污染控制台
function resolveFullChromium() {
  const home = process.env.LOCALAPPDATA || join(process.env.USERPROFILE || '', 'AppData', 'Local')
  const dir = join(home, 'ms-playwright')
  if (!existsSync(dir)) return ''
  const revs = readdirSync(dir)
    .filter((n) => /^chromium-\d+$/.test(n))
    .sort((a, b) => Number(b.split('-')[1]) - Number(a.split('-')[1]))
  for (const r of revs) {
    const candidate = join(dir, r, 'chrome-win64', 'chrome.exe')
    if (existsSync(candidate)) return candidate
  }
  return ''
}

const ok = (body) => ({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 0, message: 'ok', data: body }) })
const fail = (status, code, message) => ({
  status,
  contentType: 'application/json',
  body: JSON.stringify({ code, message, traceId: 'check-recommend' })
})

const problems = []
const browser = await chromium.launch((process.env.UI_CHROMIUM || resolveFullChromium()) ? { executablePath: process.env.UI_CHROMIUM || resolveFullChromium() } : {})
const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
const page = await ctx.newPage()

// 管理员：没有学生档案，/users/me 与 /users/me/classmates 都会失败；
// 但可见学生范围非空，课程与社团按第一个可见学生出数。
await ctx.addInitScript(() => {
  localStorage.setItem('campus.token', 'stub-token')
  localStorage.setItem('campus.user', JSON.stringify({ userId: 1, account: 'admin', name: '管理员', roles: ['ADMIN'], scope: 'ALL' }))
})

// 只拦真实的网关接口。用 glob '**/api/**' 会把 /src/api/index.js 这个模块
// 也挡下来，页面直接白屏——这正是它第一次跑出来「0 个区块」的原因。
await page.route(/^https?:\/\/[^/]+\/api\//, async (route) => {
  const url = new URL(route.request().url())
  const path = url.pathname.replace(/^\/api/, '')
  const method = route.request().method()
  if (method === 'GET' && path === '/auth/permissions') {
    return route.fulfill(ok({ permissions: ['graph:recommend:read'], menus: [], scope: 'ALL' }))
  }
  // 布局壳的未读角标会读 byType，给错形状会在渲染期抛错并整页白屏，
  // 那样测到的就不是推荐页本身了
  if (method === 'GET' && path === '/notify/unread-count') {
    return route.fulfill(ok({ total: 0, byType: { WARNING: 0, NOTICE: 0, SYSTEM: 0 } }))
  }
  if (method === 'GET' && path === '/users/me') {
    return route.fulfill(fail(404, 40002, '学生不存在'))
  }
  if (method === 'GET' && path === '/users/students') {
    return route.fulfill(ok({ records: [{ studentId: 20210001, name: '演示学生' }], total: 1 }))
  }
  if (method === 'GET' && path === '/graph/recommend/courses') {
    return route.fulfill(ok([
      { courseId: 1023, courseName: '课程23', score: 1.0, reason: '19 位和你兴趣相似的同学选了这课程' },
      { courseId: 1024, courseName: '课程24', score: 0.8954, reason: '16 位和你兴趣相似的同学选了这课程' }
    ]))
  }
  if (method === 'GET' && path === '/graph/recommend/clubs') {
    return route.fulfill(ok([{ clubId: 7, clubName: '社团7', score: 0.8, reason: '社群重合度较高' }]))
  }
  if (method === 'GET' && path === '/users/me/classmates') {
    // 这一条就是门禁失败项里断言对象：管理员没有学生档案，后端给 404
    return route.fulfill(fail(404, 40002, '学生不存在'))
  }
  return route.fulfill(ok(null))
})


// 控制台噪音白名单与 check-ui.mjs 同一口径：本脚本没有后端，WebSocket 与
// 静态资源 404 是环境差异，推荐接口失败则已由页面文案承担说明责任。
const IGNORE = [
  /favicon/i,
  /ResizeObserver loop/i,
  /Failed to load resource/i,
  /WebSocket/i,
  /status of 4\d\d/i,
  /status of 5\d\d/i,
  /\[recommend\] 加载失败 code=40002/
]
const bag = []
page.on('console', (m) => {
  if (m.type() !== 'error' && m.type() !== 'warning') return
  const t = m.text()
  if (IGNORE.some((re) => re.test(t))) return
  bag.push(m.type() + ': ' + t)
})
page.on('pageerror', (e) => bag.push('pageerror: ' + e.message))

await page.goto(BASE + '/#/student/recommend', { waitUntil: 'domcontentloaded' })
await page.waitForTimeout(2500)
await page.screenshot({ path: join(shotDir, 'rec-admin.png') })

const sections = page.locator('.rec-section')
const sectionCount = await sections.count()
if (sectionCount < 3) problems.push('推荐页只渲染了 ' + sectionCount + ' 个区块，应为课程/社团/同学三个')

const courseRows = await page.locator('.rec-section').nth(0).locator('.data-list li').count()
if (courseRows === 0) problems.push('课程区块没有出数：同学一条失败把已拿到的课程结果一起丢了')

const clubRows = await page.locator('.rec-section').nth(1).locator('.data-list li').count()
if (clubRows === 0) problems.push('社团区块没有出数：同学一条失败把已拿到的社团结果一起丢了')

const mateText = await page.locator('.rec-section').nth(2).innerText().catch(() => '')
if (!mateText.includes('没有这一块')) {
  problems.push('同学区块未说明「非学生账号没有同学圈」，实际文案：' + mateText.replace(/\s+/g, ' ').slice(0, 80))
}

// 空态整页不该出现：出现即说明又回到了「一条失败清空全部」的老路径
if ((await page.locator('.rec-empty').count()) > 0) {
  problems.push('页面回落成「没有可展示的推荐」空态，区块数据被整体丢弃')
}

if (bag.length) problems.push('控制台：' + bag.slice(0, 3).join(' | '))

await ctx.close()
await browser.close()

console.log('[推荐页·管理员视角] 区块 ' + sectionCount + ' 个，课程 ' + courseRows + ' 行，社团 ' + clubRows + ' 行，截图 .ui-shots/rec-admin.png')
if (problems.length) {
  problems.forEach((p) => console.error('  FAIL ' + p))
  process.exit(1)
}
console.log('[推荐页·管理员视角] 全部通过')
