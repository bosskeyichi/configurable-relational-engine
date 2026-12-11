#!/usr/bin/env node
// 接单闭环四段 Tab 的形态回归：发布 / 候选 / 闭环 / 评价。
//
// 为什么用接口拦截：E-3 的四段闭环要真实写入图数据，跑一次得先起 graph-service、
// 切到 service-dispatch、灌图，成本高且会改数据。这里锁界面形态与文案口径
// （规范 8.6/8.7 红线：状态枚举原文不上屏、前缀 ID 不上屏、按钮随状态切换），
// 真数据链路由 check-scene-switch.mjs 与接口冒烟承担。
//
// 断言：
//   1. 四段 Tab 齐全（发布 / 候选 / 闭环 / 评价）
//   2. 闭环 Tab 显示界面用语，不出现 published/accepted 枚举原文
//   3. 待接单时有「接下此单」；已接单时该按钮消失
//   4. 全屏文案无前缀 ID（TK:/WK:/RQ:）
//
// 用法（需先起 vite dev 或 preview）：
//   node scripts/check-order-flow.mjs --base=http://127.0.0.1:5199
import { chromium } from 'playwright'
import { mkdirSync, readdirSync, existsSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = dirname(fileURLToPath(import.meta.url)) + '/..'
const shotDir = join(root, '.ui-shots')
mkdirSync(shotDir, { recursive: true })

const arg = process.argv.find((a) => a.startsWith('--base='))
const BASE = arg ? arg.slice(7) : 'http://127.0.0.1:5173'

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
const IGNORE = [/favicon/i, /ResizeObserver loop/i, /Failed to load resource/i, /WebSocket/i, /status of 4\d\d/i, /\[graph\] 查询失败/, /\[order\]/]

const problems = []
const browser = await chromium.launch((process.env.UI_CHROMIUM || resolveFullChromium()) ? { executablePath: process.env.UI_CHROMIUM || resolveFullChromium() } : {})

async function openDetail(page) {
  const clicked = await page.evaluate(() => {
    const el = document.querySelector('.sm-label')
    if (!el) return false
    el.click()
    return true
  })
  if (clicked) await page.waitForTimeout(1000)
  return (await page.locator('.g-detail').count()) > 0
}

async function runCase(name, orderStatus) {
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  await ctx.addInitScript(() => {
    localStorage.setItem('campus.token', 'stub-token')
    localStorage.setItem('campus.user', JSON.stringify({ userId: 1, account: 'admin', name: '管理员', roles: ['ADMIN'], scope: 'ALL' }))
  })
  const page = await ctx.newPage()
  const bag = []
  page.on('console', (m) => {
    if (m.type() !== 'error' && m.type() !== 'warning') return
    if (IGNORE.some((re) => re.test(m.text()))) return
    bag.push(m.type() + ': ' + m.text().slice(0, 140))
  })
  page.on('pageerror', (e) => bag.push('pageerror: ' + e.message.slice(0, 140)))

  await page.route(/^https?:\/\/[^/]+\/api\//, async (route) => {
    const url = new URL(route.request().url())
    const path = url.pathname.replace(/^\/api/, '')
    if (path === '/auth/permissions') return route.fulfill(ok({ permissions: [], menus: [], scope: 'ALL' }))
    if (path === '/notify/unread-count') return route.fulfill(ok({ total: 0, byType: { WARNING: 0, NOTICE: 0, SYSTEM: 0 } }))
    if (path === '/users/me') return route.fulfill({ status: 404, contentType: 'application/json', body: JSON.stringify({ code: 40002, message: '学生不存在' }) })
    if (path === '/users/students') return route.fulfill(ok({ records: [{ studentId: 20210001, name: '演示学生' }], total: 1 }))
    if (/^\/graph\/order\/.+\/status$/.test(path)) {
      return route.fulfill(ok({ taskId: 'T1', status: orderStatus, published: true, open: orderStatus === 'published', terminal: orderStatus === 'completed', sceneId: 'service-dispatch' }))
    }
    if (path.startsWith('/graph/graph')) {
      const type = url.searchParams.get('centerType')
      if (type === 'TASK') return route.fulfill(ok({ nodes: [{ id: 'TK:1', label: 'Task', name: '代取快递', props: {} }], edges: [], stats: {} }))
      return route.fulfill(ok({ nodes: [{ id: 'S:20210001', label: 'Student', name: '演示学生', props: {} }], edges: [], stats: {} }))
    }
    if (path === '/graph/match/bilateral') return route.fulfill(ok({ taskId: 'T1', taskName: '代取快递', scorer: 'bilateral-min', asOf: '', items: [] }))
    if (path === '/graph/rank/courses') return route.fulfill(ok([]))
    if (path === '/graph/communities') return route.fulfill(ok([]))
    if (path === '/graph/student/20210001/tags') return route.fulfill(ok({}))
    return route.fulfill(ok(null))
  })

  await page.goto(BASE + '/#/student/graph', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(2600)

  const opened = await openDetail(page)
  if (!opened) {
    problems.push(name + '：点节点后详情浮层没有打开')
    await ctx.close()
    return { tabs: 0, buttons: [], text: '' }
  }

  const tabs = await page.locator('.d-tabs .d-tab').allInnerTexts()
  const expected = ['发布', '候选', '闭环', '评价']
  for (const label of expected) {
    if (!tabs.includes(label)) problems.push(name + '：缺少「' + label + '」Tab，实际 ' + JSON.stringify(tabs))
  }

  // 切到闭环 Tab
  await page.locator('.d-tabs .d-tab', { hasText: '闭环' }).first().click()
  await page.waitForTimeout(900)
  const detailText = await page.locator('.g-detail').innerText()
  const buttons = await page.locator('.g-detail button').allInnerTexts()

  for (const raw of ['published', 'accepted', 'completed', 'cancelled']) {
    if (detailText.includes(raw)) problems.push(name + '：闭环区出现状态枚举原文 ' + raw)
  }
  if (/TK:|WK:|RQ:/.test(detailText)) problems.push(name + '：闭环区出现前缀 ID')
  if (!/待接单|已接单|已完成|已取消|未发布/.test(detailText)) problems.push(name + '：闭环区没有可读状态')

  const hasAccept = buttons.some((b) => b.includes('接下此单'))
  if (orderStatus === 'published' && !hasAccept) problems.push(name + '：待接单却没有「接下此单」按钮')
  if (orderStatus !== 'published' && hasAccept) problems.push(name + '：非待接单状态仍给出「接下此单」按钮')

  await page.screenshot({ path: join(shotDir, 'order-' + name + '.png') })

  // 评价 Tab 的打分控件
  await page.locator('.d-tabs .d-tab', { hasText: '评价' }).first().click()
  await page.waitForTimeout(700)
  const stars = await page.locator('.d-star').count()
  if (stars < 15) problems.push(name + '：评价区星级控件不足 15 个（三项各 5 档），实际 ' + stars)

  if (bag.length) problems.push(name + ' 控制台：' + bag.slice(0, 3).join(' | '))
  await ctx.close()
  return { tabs: tabs.length, buttons, text: detailText.slice(0, 120) }
}

const published = await runCase('published', 'published')
const accepted = await runCase('accepted', 'accepted')
await browser.close()

console.log('[接单闭环实走] 待接单 Tab=' + published.tabs + ' 按钮=' + JSON.stringify(published.buttons))
console.log('[接单闭环实走] 已接单 Tab=' + accepted.tabs + ' 按钮=' + JSON.stringify(accepted.buttons))
if (problems.length) {
  problems.forEach((p) => console.error('  FAIL ' + p))
  process.exit(1)
}
console.log('[接单闭环实走] 全部通过')
