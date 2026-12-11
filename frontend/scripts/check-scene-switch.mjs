#!/usr/bin/env node
// 接单区块的场景能力实走：同一页面在两种场景下必须给出不同形态。
//
// 为什么用接口拦截而不是连真后端：D-01 的形态是「区块在、点开是空的」，
// 要复现它只需要两种情况——任务类型被拒（40001）与任务类型可用。
// 连真后端还要起 auth/user/gateway、灌接单数据、登录，跑一次成本极高，
// 而接单数据本身要等 E2-3 的写接口才有。这里只把这两种判定形态锁住，
// 真数据链路由接口冒烟与后续 E2-3 的用例承担。
//
// 断言的两面（缺一不可）：
//   1. campus（TASK → 40001）：接单 Tab 整组隐藏 + 给出可执行说明，不能展示空壳
//   2. service-dispatch（TASK 正常）：接单 Tab 出现，匹配面板可打开
//
// 用法（需先起 vite dev 或 preview）：
//   node scripts/check-scene-switch.mjs --base=http://127.0.0.1:5199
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
const fail = (code, message) => ({ status: 200, contentType: 'application/json', body: JSON.stringify({ code, message, traceId: 'check-scene' }) })

const IGNORE = [/favicon/i, /ResizeObserver loop/i, /Failed to load resource/i, /WebSocket/i, /status of 4\d\d/i, /status of 5\d\d/i, /\[graph\] 查询失败/]

const problems = []
const browser = await chromium.launch((process.env.UI_CHROMIUM || resolveFullChromium()) ? { executablePath: process.env.UI_CHROMIUM || resolveFullChromium() } : {})

// 两个场景下的接口响应：只有 TASK 图查询的返回不同，其余保持可用
async function runCase(name, taskReply, expect) {
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  await ctx.addInitScript(() => {
    localStorage.setItem('campus.token', 'stub-token')
    localStorage.setItem('campus.user', JSON.stringify({ userId: 1, account: 'admin', name: '管理员', roles: ['ADMIN'], scope: 'ALL' }))
  })
  const page = await ctx.newPage()
  const bag = []
  page.on('console', (m) => {
    if (m.type() !== 'error' && m.type() !== 'warning') return
    const t = m.text()
    if (IGNORE.some((re) => re.test(t))) return
    bag.push(m.type() + ': ' + t.slice(0, 140))
  })
  page.on('pageerror', (e) => bag.push('pageerror: ' + e.message.slice(0, 140)))

  await page.route(/^https?:\/\/[^/]+\/api\//, async (route) => {
    const url = new URL(route.request().url())
    const path = url.pathname.replace(/^\/api/, '')
    if (path === '/auth/permissions') return route.fulfill(ok({ permissions: [], menus: [], scope: 'ALL' }))
    // 管理员没有自己的学号：学号解析走「可见范围内第一个学生」，不给这条就永远没有中心节点
    if (path === '/users/me') return route.fulfill(fail(404, '学生不存在'))
    if (path === '/users/students') return route.fulfill(ok({ records: [{ studentId: 20210001, name: '演示学生' }], total: 1 }))
    if (path === '/notify/unread-count') return route.fulfill(ok({ total: 0, byType: { WARNING: 0, NOTICE: 0, SYSTEM: 0 } }))
    if (path.startsWith('/graph/graph')) {
      const type = url.searchParams.get('centerType')
      if (type === 'TASK') return route.fulfill(taskReply)
      return route.fulfill(ok({
        nodes: [{ id: 'S:20210001', label: 'Student', name: '演示学生', props: { potential: 0.62 } }],
        edges: [],
        stats: { asOfApplied: false }
      }))
    }
    if (path === '/graph/rank/courses') return route.fulfill(ok([{ rank: 1, courseId: 1042, courseName: '课程42', pagerank: 0.0085 }]))
    if (path === '/graph/communities') return route.fulfill(ok([]))
    if (path === '/graph/student/20210001/tags') return route.fulfill(ok({}))
    if (path === '/graph/match/bilateral') return route.fulfill(ok({ items: [], scorer: 'bilateral-min', asOf: '', taskName: '' }))
    // 图谱下拉从 current 取实体类型、数据标注从 node-catalog 取；
    // 这两条在图谱场景化后新增，缺了会导致中心节点解析失败、标签不渲染。
    if (path === '/graph/scene/current') return route.fulfill(ok({
      sceneId: name === 'campus' ? 'campus' : 'service-dispatch',
      name: name,
      entityTypes: [{ key: 'student', label: '学生', graphLabel: 'Student' }, { key: 'task', label: '任务', graphLabel: 'Task' }],
      abilities: name === 'campus' ? [] : ['dispatch']
    }))
    if (path === '/graph/admin/node-catalog/stats') return route.fulfill(ok({ byType: { Student: 1, Task: 1 } }))
    return route.fulfill(ok(null))
  })

  await page.goto(BASE + '/#/student/graph', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(2600)
  await page.screenshot({ path: join(shotDir, 'scene-' + name + '.png') })

  // 标签是屏幕空间 div，但 Vue 的 @click.stop 需要真实指针事件；
  // 合成事件 el.click() 打不开详情，门禁会长期假失败。
  const label = page.locator('.sm-label').first()
  if (await label.count()) {
    await label.click({ timeout: 3000 }).catch(() => {})
    await page.waitForTimeout(1200)
  }
  const detailOpen = await page.locator('.g-detail').count()
  if (!detailOpen) problems.push(name + '：点节点后详情浮层没有打开，无法判断接单区块形态')

  const tabCount = await page.locator('.d-tabs').count()
  const hintShown = (await page.locator('body').innerText()).includes('当前场景没有任务类型')

  if (expect === 'hidden') {
    if (tabCount > 0) problems.push(name + '：当前场景不支持任务类型，接单 Tab 仍显示（空壳）')
    if (!hintShown) problems.push(name + '：接单区块隐藏后没有给出说明，用户不知道去哪儿开')
  } else {
    if (tabCount === 0) problems.push(name + '：场景支持任务类型，接单 Tab 却未显示')
    if (hintShown) problems.push(name + '：场景支持任务类型，却提示没有任务类型')
  }
  if (bag.length) problems.push(name + ' 控制台：' + bag.slice(0, 3).join(' | '))

  await ctx.close()
  return { name, tabCount, hintShown }
}

// campus：任务类型不在目录
const campus = await runCase('campus', fail(40001, '当前场景 campus 不支持节点类型 TASK，可选：Student/Course/Teacher/Club/Dorm/Dept/Major'), 'hidden')
// service-dispatch：任务类型可用
const dispatch = await runCase('service-dispatch', ok({
  nodes: [{ id: 'TK:1', label: 'Task', name: '代取快递', props: { budget: 8, status: 'published' } }],
  edges: [],
  stats: { asOfApplied: false }
}), 'shown')

await browser.close()

console.log('[接单场景实走] campus 接单Tab=' + campus.tabCount + ' 提示=' + campus.hintShown +
  '；service-dispatch 接单Tab=' + dispatch.tabCount + ' 提示=' + dispatch.hintShown)
if (problems.length) {
  problems.forEach((p) => console.error('  FAIL ' + p))
  process.exit(1)
}
console.log('[接单场景实走] 全部通过')
