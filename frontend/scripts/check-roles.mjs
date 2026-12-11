#!/usr/bin/env node
// 默认入口三态回归：学生 / 教师 / 管理员分别登录后进入图谱页，
// 断言中心节点被解析成业务学号（不是登录账号主键），且默认入口不出现空白图。
//
// 为什么单独成脚本：B-01 的缺陷是"页面能打开、但图是空的"，
// 通用冒烟只看关键元素存在，抓不到"查了但没数据"。
import { chromium } from 'playwright'
import { mkdirSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = dirname(fileURLToPath(import.meta.url)) + '/..'
const shotDir = join(root, '.ui-shots')
mkdirSync(shotDir, { recursive: true })

const arg = process.argv.find((a) => a.startsWith('--base='))
const BASE = arg ? arg.slice(7) : 'http://127.0.0.1:5173'
const url = (p) => BASE + '/#' + p
const exe = process.env.UI_CHROMIUM || ''

// 真实服务下口令只从环境变量注入；旧 mock 口令不能证明后端接通。
//
// 三角色分别注入，不再共用一个 UI_PASSWORD。
// 为什么：三个角色在真实环境里口令本就不同，共用一个值只能证明"某一个角色的口令能用"，
// 另两个角色登录失败时会被误判成"角色功能坏了"，而实际是口令不对——
// 判据把环境问题伪装成功能缺陷，是最难查的那类假红。
// 变量名沿用 t68 在 check-motion-gate.mjs 里定的约定（UI_STUDENT_PASSWORD 等），
// 未单独设置时回退到 UI_PASSWORD / DEMO_PWD，保持旧的单口令用法仍可跑。
const FALLBACK = process.env.UI_PASSWORD || process.env.DEMO_PWD || ''

// 登录账号 → 期望的中心节点形态：业务学号是 8 位，账号主键是 1–4 位
const ROLES = [
  { account: process.env.UI_STUDENT_ACCOUNT || '20210001',
    password: process.env.UI_STUDENT_PASSWORD || FALLBACK, name: '学生' },
  { account: process.env.UI_TEACHER_ACCOUNT || '10001',
    password: process.env.UI_TEACHER_PASSWORD || FALLBACK, name: '教师' },
  { account: process.env.UI_ADMIN_ACCOUNT || 'admin',
    password: process.env.UI_ADMIN_PASSWORD || FALLBACK, name: '管理员' }
]

// 至少要有一种口令来源，否则三个角色都登录不了，跑下去只会得到三条"登录失败"噪声。
const anyPassword = ROLES.some((r) => r.password)
if (!anyPassword) {
  console.error('[三态回归] 缺少真实登录口令：请设置 UI_STUDENT_PASSWORD / UI_TEACHER_PASSWORD / UI_ADMIN_PASSWORD，或统一用 UI_PASSWORD / DEMO_PWD')
  process.exit(2)
}
// 缺哪个角色就点名，不静默用空口令去试——空口令登录失败会看起来像"角色功能坏了"。
const missing = ROLES.filter((r) => !r.password).map((r) => r.name)
if (missing.length > 0) {
  console.error('[三态回归] 以下角色没有口令，无法验证：' + missing.join('、') +
    '（请设 UI_STUDENT_PASSWORD / UI_TEACHER_PASSWORD / UI_ADMIN_PASSWORD）')
  process.exit(2)
}

const problems = []
const ok = (cond, msg) => { if (!cond) problems.push(msg) }

// 就绪判定用真实信号，不用固定 sleep：本机 graph-service 主机名首解析实测 7.29s，
// 固定等 2.2s/2.6s 会把「还没查到」判成「图是空的」——那是脚本的误报，不是产品缺陷。
// 超时值只是上限；判据本身没有放宽（仍然要求中心 ID 是 8 位学号、节点数 > 0、标签 > 0）。
const READY_TIMEOUT = Number(process.env.UI_READY_TIMEOUT || 20000)

const browser = await chromium.launch(exe ? { executablePath: exe } : {})

for (const role of ROLES) {
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()
  const bag = []
  page.on('console', (m) => {
    if (m.type() !== 'error') return
    const t = m.text()
    if (/Failed to load resource|net::ERR|status of \d{3}|WebSocket|ResizeObserver/i.test(t)) return
    bag.push(t)
  })
  page.on('pageerror', (e) => bag.push('pageerror: ' + e.message))

  await page.goto(url('/login'), { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('input[placeholder*="学号"], input[placeholder*="工号"]', { timeout: READY_TIMEOUT })
  await page.fill('input[placeholder*="学号"], input[placeholder*="工号"]', role.account)
  await page.fill('input[type="password"]', role.password)
  await page.click('button:has-text("登录")')
  // 离开登录页即登录成功，不猜跳转耗时
  await page.waitForURL((u) => !/#\/login/.test(String(u)), { timeout: READY_TIMEOUT })

  // 默认入口：登录后落到画像，再进图谱（图谱是该角色的默认分析页）
  await page.goto(url('/student/graph'), { waitUntil: 'domcontentloaded' })
  // 就绪信号是「中心 ID 输入框已挂上且有值 + 元信息行出现节点数」：
  // 这两件事同时成立才说明查询真的回来了，等它们比等固定时长可靠。
  await page.waitForFunction(
    () => {
      const input = document.querySelector('.q-id input')
      const meta = document.querySelector('.g-meta')
      if (!input || !input.value || !meta) return false
      return /(\d+)\s*节点/.test(meta.textContent || '')
    },
    undefined,
    { timeout: READY_TIMEOUT }
  )

  // 中心 ID 必须是业务学号：8 位数字，不能是 1/4 这类账号主键
  // el-input 的 class 落在包裹层，真正的输入框在内部
  const centerId = await page.inputValue('.q-id input')
  ok(/^\d{8}$/.test(centerId), role.name + ' 的中心节点不是业务学号：' + JSON.stringify(centerId))

  // 图里必须有节点：空白图 = 查到了不存在的中心
  // 元信息行形如「9 节点 · 8 关系」，取第一个数字
  const nodeCount = await page.evaluate(() => {
    const el = document.querySelector('.g-meta')
    if (!el) return -1
    const m = el.textContent.match(/(\d+)\s*节点/)
    return m ? Number(m[1]) : -1
  })
  ok(nodeCount > 0, role.name + ' 的图是空的（节点数 ' + nodeCount + '）')
  // 标签层由 StarMap3D 的 visibleLabels 驱动：初始是空数组（StarMap3D.vue:101），
  // 要等 3D 场景算出每个节点的屏幕坐标后才填充。判据原来直接 count()，
  // 在标签填充前就数，得到 0 就判「没有任何节点标签」——实测该页面标签有 12 个，
  // 是判据查得太早，不是组件没产出。
  //
  // 用 waitForFunction 等「明确的渲染产物」出现，不用固定 sleep：
  // 固定时长在不同机器上要么白等要么仍不够。等满 8s 仍没有才判失败，
  // 失败信息写清是「渲染未产出标签」，不把渲染慢伪装成通过。
  let labels = 0
  try {
    await page.waitForFunction(() => document.querySelectorAll('.sm-label').length > 0, null,
      { timeout: 8000 })
    labels = await page.locator('.sm-label').count()
  } catch {
    labels = 0
  }
  ok(labels > 0, role.name + ' 渲染未产出标签（等 8s 后 .sm-label 仍为 0）')

  await page.screenshot({ path: join(shotDir, 'role-' + role.name + '-graph.png') })
  ok(bag.length === 0, role.name + ' 控制台异常：' + bag.slice(0, 2).join(' | '))
  await ctx.close()
}

// —— B-03：无权访问页不得出现角色枚举 ——
{
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()
  // /403 不是公开路由，未登录会被守卫踢回登录页，所以先登录再看
  await page.goto(url('/login'), { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('input[placeholder*="学号"], input[placeholder*="工号"]', { timeout: READY_TIMEOUT })
  // 403 页检查用管理员账号：取 ROLES 里管理员那条的口令，
  // 不再引用已删除的全局 PASSWORD（改成三角色独立口令后那个常量没有了）。
  const adminRole = ROLES.find((r) => r.account === (process.env.UI_ADMIN_ACCOUNT || 'admin'))
  await page.fill('input[placeholder*="学号"], input[placeholder*="工号"]', adminRole.account)
  await page.fill('input[type="password"]', adminRole.password)
  await page.click('button:has-text("登录")')
  await page.waitForURL((u) => !/#\/login/.test(String(u)), { timeout: READY_TIMEOUT })
  // 直接构造带 need 参数的 403 地址：路由守卫就是这么传的
  await page.goto(url('/403?need=ADMIN,COURSE'), { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('.forbidden', { timeout: READY_TIMEOUT })
  const text = await page.locator('body').innerText()
  ok(!/ADMIN|COURSE|STUDENT|TEACHER/.test(text), '无权访问页出现角色枚举：' + (text.match(/ADMIN|COURSE|STUDENT|TEACHER/) || [''])[0])
  // 文案与 ForbiddenView.vue:5 的实际实现对齐：空态骨架（state-block）在重构后统一成
  // 「当前账号没有这个页面的权限」。断言的是「有业务语言说明、不是裸报错」，措辞随实现走。
  ok(text.includes('没有这个页面的权限'), '无权访问页缺少业务语言提示')
  await page.screenshot({ path: join(shotDir, 'forbidden.png') })
  await ctx.close()
}

await browser.close()

console.log('[三态回归] 学生 / 教师 / 管理员默认入口 + 403 文案')
if (problems.length) {
  problems.forEach((p) => console.error('  FAIL ' + p))
  process.exit(1)
}
console.log('[三态回归] 全部通过')
