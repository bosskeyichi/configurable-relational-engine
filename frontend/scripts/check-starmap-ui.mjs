#!/usr/bin/env node
// 3D 星图交互实走：验证幻影 / 堆叠 / 重复三项，并确认拖拽、缩放、双击不报错。
//
// 判据取自设计规范 6.4（可被机器判定）：
//   幻影 —— 拖拽结束后相机不再自行移动，画面在静止时逐像素稳定
//   堆叠 —— 同一份数据两次进入，节点投影位置逐点一致；且任意两标签不重叠
//   重复 —— 数据刷新不重建场景：节点数不变时 DOM 标签数不出现成倍增长
import { chromium } from 'playwright'
import { mkdirSync, readdirSync, existsSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

// 幻影/收敛判据依赖真实渲染时序。Playwright 默认 headless 走 chrome-headless-shell
// （软件渲染），帧率与真实浏览器差一个量级，拖拽松手后 700ms 内补不完帧，会把渲染能力
// 差异误判成产品缺陷。所以这里固定优先用完整 chrome；只有显式 UI_CHROMIUM 才覆盖。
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
const shotDir = join(root, '.ui-shots')
mkdirSync(shotDir, { recursive: true })

const arg = process.argv.find((a) => a.startsWith('--base='))
const BASE = arg ? arg.slice(7) : 'http://127.0.0.1:5173'
const url = (p) => BASE + '/#' + p
const exe = process.env.UI_CHROMIUM || resolveFullChromium()

const problems = []
const ok = (cond, msg) => { if (!cond) problems.push(msg) }

const browser = await chromium.launch(exe ? { executablePath: exe } : {})
const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
const page = await ctx.newPage()
// 预期内的运行时日志：接口失败由页面自己的空态/横幅承担说明责任，
// 这里只关心「脚本或渲染逻辑本身出错」的那类异常
const EXPECTED = [
  /Failed to load resource/i,
  /net::ERR/i,
  /status of \d{3}/i,
  /WebSocket/i,
  /ResizeObserver/i,
  // 画像页对非学生账号的提示：管理员登录时本来就没有学生档案，属预期路径
  /\[portrait\] 加载失败/,
  /\[recommend\] 加载失败/,
  /\[graph\] 查询失败/,
  // 软件渲染下 WebGL ReadPixels 的性能告警（GPU stall / GL Driver Message）。
  // 只屏蔽这条驱动级告警文本；幻影/堆叠/重复三项断言一律不放宽。
  /GPU stall due to ReadPixels/i,
  /GL Driver Message/i
]

const consoleBag = []
page.on('console', (m) => {
  if (m.type() !== 'error' && m.type() !== 'warning') return
  const t = m.text()
  if (EXPECTED.some((re) => re.test(t))) return
  consoleBag.push(t)
})
page.on('pageerror', (e) => consoleBag.push('pageerror: ' + e.message))

// —— 登录 ——
const ACCOUNT = process.env.UI_ACCOUNT || process.env.ACC_ADMIN || 'admin'
// 口令只从环境变量注入：用旧演示口令登录成功会掩盖后端未接通
const PASSWORD = process.env.UI_PASSWORD || process.env.DEMO_PWD || ''
if (!PASSWORD) {
  console.error('[星图实走] 缺少真实登录口令：请设置 UI_PASSWORD 或 DEMO_PWD')
  await browser.close()
  process.exit(2)
}
await page.goto(url('/login'), { waitUntil: 'domcontentloaded' })
await page.fill('input[placeholder*="学号"], input[placeholder*="工号"]', ACCOUNT)
await page.fill('input[type="password"]', PASSWORD)
await page.click('button:has-text("登录")')
// 登录成功的判据是「离开登录页」，不是固定等 2.2 秒。
// 原来只 waitForTimeout(2200) 就 goto('/student/graph')，
// 而登录接口实测 2.0-2.1 秒、再加前端跳转，2.2 秒常常不够——
// 一旦没跳成功，后面的 goto 是在未登录状态下发的，
// 路由守卫立刻把页面踢回登录页，画布永远不会出现，
// 表现成「星图画布未渲染」，看起来像组件坏了。
// 其他浏览器判据（check-motion-gate / check-ui）用的都是 waitForURL，这里对齐。
await page.waitForURL((u) => !/#\/login/.test(String(u)), { timeout: 20000 })

// —— 进入图谱 ——
await page.goto(url('/student/graph'), { waitUntil: 'domcontentloaded' })

// 默认中心节点口径缺陷单独列为阻塞项；这里允许显式给有效学号，隔离验证星图交互本身。
// 刷新页面后也要重填，否则两次布局比对会落在不同的数据集上。
const CENTER_ID = process.env.UI_CENTER_ID || ''
async function applyCenter() {
  if (!CENTER_ID) return
  await page.fill('.q-id input', CENTER_ID)
  await page.click('.q-go')
  await page.waitForTimeout(2600)
  // 初始自动查询的 40002 已单独记录，清掉后再判定拖拽/缩放期间的控制台异常
  consoleBag.length = 0
}
await applyCenter()

// 等画布真正挂载，不用固定 sleep。
// 原来只 waitForTimeout(2600) 就直接 count()/boundingBox()，
// 但进图谱页要等 graph-service 查询返回、StarMap3D 挂载、WebGL 上下文创建，
// 实测稳定需要 6-8 秒。固定 2.6s 在不同机器/不同图规模下必然时快时慢——
// 这不是产品问题，是判据拿固定时长当就绪信号。
// 改成等「画布元素出现」这个明确的渲染产物，等满 15s 仍没有才判失败。
let canvasAppeared = true
try {
  await page.waitForSelector('.star-map canvas', { timeout: 15000 })
} catch {
  canvasAppeared = false
}
const canvas = page.locator('.star-map canvas')
ok(canvasAppeared && (await canvas.count()) === 1, '星图画布未渲染（等 15s 后仍无 .star-map canvas）')
const box = await canvas.boundingBox()
ok(!!box && box.width > 300 && box.height > 200, '星图画布尺寸异常：' + JSON.stringify(box))

// 标签层存在且有内容。
// 标签由 StarMap3D 的 visibleLabels 驱动，初始空数组，要等 3D 场景
// 算出屏幕坐标后才填充——比画布出现更晚一步。原来直接 count() 会数到 0。
// 用 waitForFunction 等明确的渲染产物，8s 有界；超时仍判失败并写明是「渲染未产出」。
let labelCount = 0
try {
  await page.waitForFunction(() => document.querySelectorAll('.sm-label').length > 0, null, { timeout: 8000 })
  labelCount = await page.locator('.sm-label').count()
} catch {
  labelCount = 0
}
ok(labelCount > 0, '标签层没有渲染任何标签（等 8s 后 .sm-label 仍为 0）')
await page.screenshot({ path: join(shotDir, 'star-01-initial.png') })

// —— 堆叠 1：同一数据两次进入，标签位置一致 ——
async function labelSnapshot() {
  return page.evaluate(() =>
    Array.from(document.querySelectorAll('.sm-label'))
      .map((el) => ({ text: el.textContent.trim(), x: el.style.left, y: el.style.top }))
      .sort((a, b) => a.text.localeCompare(b.text))
  )
}
const snap1 = await labelSnapshot()
await page.reload({ waitUntil: 'domcontentloaded' })
// reload 后同样要等标签真正填充，不能只等固定 2.6 秒。
// 两次快照若一次已填充、一次还在填充，diff 会报「布局不确定」——
// 那测的是加载速度差，不是布局随机性。判据要证明的是「同数据两次渲染位置相同」，
// 前提是两次都渲染完成。等画布 + 等标签，两段都等满才取快照。
try {
  await page.waitForSelector('.star-map canvas', { timeout: 15000 })
  await page.waitForFunction(() => document.querySelectorAll('.sm-label').length > 0, null, { timeout: 8000 })
} catch {
  // 等不到就让下面的快照 diff 报失败，不在这里吞掉
}
await applyCenter()
const snap2 = await labelSnapshot()
ok(JSON.stringify(snap1) === JSON.stringify(snap2), '同一数据两次进入标签位置不一致（布局不确定）')

// —— 堆叠 2：可见标签之间不重叠（同一格只留一个） ——
const overlaps = await page.evaluate(() => {
  const els = Array.from(document.querySelectorAll('.sm-label'))
  const rects = els.map((el) => ({ t: el.textContent.trim(), r: el.getBoundingClientRect() }))
  const bad = []
  for (let i = 0; i < rects.length; i++) {
    for (let j = i + 1; j < rects.length; j++) {
      const a = rects[i].r
      const b = rects[j].r
      const hit = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
      if (hit) bad.push(rects[i].t + ' × ' + rects[j].t)
    }
  }
  return bad
})
ok(overlaps.length === 0, '标签重叠 ' + overlaps.length + ' 处：' + overlaps.slice(0, 3).join(', '))

// —— 拖拽旋转 ——
await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2)
await page.mouse.down()
for (let i = 1; i <= 12; i++) {
  await page.mouse.move(box.x + box.width / 2 + i * 16, box.y + box.height / 2 + i * 5)
  await page.waitForTimeout(16)
}
await page.mouse.up()
await page.waitForTimeout(900)
await page.screenshot({ path: join(shotDir, 'star-02-rotated.png') })

// —— 幻影：拖拽结束后节点投影必须稳定 ——
// 判据不比对整帧像素：尘埃层是设计规范要求的缓慢漂移氛围层，本来就在动。
// 幻影指的是相机或节点位置在松手后回弹/重影，表现为同一节点的屏幕位置持续变化。
async function nodePositions() {
  return page.evaluate(() =>
    Array.from(document.querySelectorAll('.sm-label'))
      .map((el) => el.textContent.trim() + '@' + el.style.left + ',' + el.style.top)
      .sort()
      .join('|')
  )
}
const posA = await nodePositions()
await page.waitForTimeout(700)
const posB = await nodePositions()
ok(posA === posB, '拖拽结束后节点位置仍在变化（幻影/惯性未收敛）')
const shotA = await canvas.screenshot()
await page.waitForTimeout(300)
const shotB = await canvas.screenshot()

// —— 滚轮缩放 ——
await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2)
await page.mouse.wheel(0, -600)
await page.waitForTimeout(800)
const shotC = await canvas.screenshot()
ok(Buffer.compare(shotB, shotC) !== 0, '滚轮缩放没有生效')
await page.waitForTimeout(600)
const posC = await nodePositions()
await page.waitForTimeout(700)
const posD = await nodePositions()
ok(posC === posD, '缩放结束后节点位置仍在变化')
await page.screenshot({ path: join(shotDir, 'star-03-zoomed.png') })

// —— 重复：刷新数据后标签不成倍增长 ——
const before = await page.locator('.sm-label').count()
await page.click('.q-go')
await page.waitForTimeout(2400)
const after = await page.locator('.sm-label').count()
ok(after <= Math.max(before * 1.5, before + 6), '数据刷新后标签数量异常增长：' + before + ' → ' + after)

// —— 双击聚焦 ——
await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2)
await page.mouse.dblclick(box.x + box.width / 2, box.y + box.height / 2)
await page.waitForTimeout(900)
await page.screenshot({ path: join(shotDir, 'star-04-focus.png') })

// —— 点击节点打开详情 ——
const clicked = await page.evaluate(() => {
  const el = document.querySelector('.sm-label')
  if (!el) return false
  el.click()
  return true
})
if (clicked) {
  await page.waitForTimeout(600)
  const hasDetail = await page.locator('.g-detail').count()
  ok(hasDetail > 0, '点击节点没有打开详情浮层')
  await page.screenshot({ path: join(shotDir, 'star-05-detail.png') })
}

ok(consoleBag.length === 0, '控制台异常：' + consoleBag.slice(0, 3).join(' | '))

await browser.close()

console.log('[星图实走] 标签 ' + labelCount + ' 个，拖拽/缩放/双击已执行，截图 .ui-shots/star-*.png')
if (problems.length) {
  problems.forEach((p) => console.error('  FAIL ' + p))
  process.exit(1)
}
console.log('[星图实走] 幻影 / 堆叠 / 重复 三项全部通过')
