// 租户守卫页（运维只读视图）的结构契约。
//
// 为什么这些断言必须在：这一页的数据只有平台运维令牌能读，浏览器门禁（check-ui 等）
// 用的是业务账号，进不去这一页——没有可执行断言兜住，改动退化不会让任何门禁变红。
//
// 断言的取向是「不能少哪几条路径」和「不能多出写入口」，不是像素：
//   1. 四态必须都在（未填令牌 / 令牌无效 / 加载中骨架 / 加载失败 / 正常）；
//   2. 只读：页面里不出现任何写接口调用；
//   3. 用量块只能有空态文案，不能出现 overview 的 nodeCount；
//   4. 令牌不落 localStorage。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const read = (p) => readFileSync(join(root, p), 'utf8')

const page = read('src/views/admin/TenantsView.vue')
const api = read('src/api/index.js')
const router = read('src/router/index.js')
const req = read('src/utils/request.js')
const constants = read('src/utils/constants.js')
const contractCheck = read('scripts/check-contract.mjs')

test('租户守卫页挂在 /admin 下且只对管理员开放菜单', () => {
  assert.match(router, /path: 'admin\/tenants'/, '路由未挂到 admin/tenants')
  const block = router.slice(router.indexOf("path: 'admin/tenants'"))
  assert.match(block.slice(0, 400), /roles: \[ROLE\.ADMIN\]/, 'admin/tenants 未限定 ADMIN 角色')
  assert.match(page, /class="tenants-page page"/, '页面缺少 page 骨架类（与大屏/管理页同一套栅格）')
})

test('四态齐全：未填令牌、令牌无效、加载骨架、加载失败、正常', () => {
  assert.match(page, /!internalToken && !loaded/, '缺少「未填令牌」态')
  assert.match(page, /v-else-if="denied"/, '缺少「令牌无效」态')
  assert.match(page, /skeletonVisible/, '缺少加载骨架')
  assert.match(page, /v-else-if="loadError"/, '缺少加载失败态')
  assert.match(page, /note-action/, '错误态缺少就地重试入口')
  assert.match(page, /v-else-if="loaded"/, '缺少正常态分支')
})

test('骨架延迟 300ms 而非每次刷新闪一下', () => {
  // 骨架先置空、300ms 后才显示，是规范 §4.6 的时长决策表要求
  assert.ok(page.includes('skeletonTimer = setTimeout'), '骨架没有走定时器控制出现时机')
  assert.ok(page.includes('}, 300)'), '骨架延迟不是 300ms')
})

test('只读：页面不调任何写接口', () => {
  for (const banned of ['method: \'post\'', 'method: \'put\'', 'method: \'delete\'']) {
    assert.ok(!page.includes(banned), '页面出现写请求：' + banned)
  }
  assert.ok(page.includes('tenantsApi.guards'), '页面没有走 tenantsApi.guards')
  assert.ok(page.includes('tenantsApi.usage'), '页面没有走 tenantsApi.usage（§4.18 单租户用量）')
  assert.ok(!/tenantsApi\.(overview|quota)/.test(page), '页面调了本次不该用的接口（overview 全库口径、quota 与 guards 同源）')
})

test('用量块接真数据：null 不渲染成 0，且不拿全库口径冒充', () => {
  // overview 的逐租户字段已改名 usedNodes/usedEdges，旧的 nodeCount/edgeCount 不能再出现
  assert.ok(!page.includes('nodeCount'), '页面出现 nodeCount（全库口径旧名）')
  assert.ok(!page.includes('edgeCount'), '页面出现 edgeCount（同上）')
  assert.ok(!/配额占用率/.test(page), '用量块出现了配额占用推断')
  // 不可得时必须走「不可用」分支，而不是走数字分支
  assert.ok(page.includes('!row.usageAvailable'), '缺少 usageAvailable=false 的分支')
  assert.ok(page.includes('不可用'), '缺少「不可用」文案（null 不能显示成 0）')
  assert.ok(page.includes('未提供'), '缺少任务数「未提供」文案')
  // 进度条只在可用时画：条的长度是「占了多少」的断言，数不出来时任何长度都是编的
  const barBlock = page.slice(page.indexOf('class="usage-bar"') - 400, page.indexOf('class="usage-bar"') + 200)
  assert.ok(/v-else class="usage-cell"/.test(barBlock), '进度条不在 usageAvailable 的 else 分支里')
  assert.ok(page.includes("transform: scaleX("), '进度条未用 transform 表达比例（§5.7 禁动布局属性）')
})

test('用量字段名区分 used* 与 max*，不混用', () => {
  assert.ok(page.includes('usedNodes'), '缺少 usedNodes')
  assert.ok(page.includes('maxNodes'), '缺少 maxNodes')
  assert.ok(page.includes('usedTasks'), '缺少 usedTasks')
  assert.ok(!/\brow\.nodes\b/.test(page), '出现了 nodes 这样的模糊字段名')
})

test('令牌不进浏览器存储', () => {
  // 只判真实的读写调用：注释里说明「不写进 localStorage」是文档，不是行为
  assert.ok(!/localStorage\.(set|get|remove)Item|\.storage\s*=|sessionStorage\./.test(page), '页面出现浏览器存储读写')
  assert.ok(!/localStorage\s*\.\s*(get|set)/.test(page), '页面出现浏览器存储读写')
  assert.ok(page.includes('令牌只用于本次请求头'), '缺少令牌用途说明')
})

test('接口层：三个接口都带内部令牌头，且不认识的管理端用静默错误', () => {
  assert.ok(api.includes("headers: { 'X-Internal-Token': internalToken }"), '缺少 X-Internal-Token 注入')
  assert.ok(api.includes('silent: true'), '缺少 silent（页面自己有四态，气泡会与页面提示重复）')
  assert.ok(req.includes('response.config?.silent'), 'request 未实现 silent 分支')
})

test('30003 与 30001 分开命名，页面才能给出「换通道」而非「换角色」的提示', () => {
  assert.match(constants, /INTERNAL_TOKEN_INVALID: 30003/, 'constants 缺少 30003 命名')
  assert.ok(page.includes('CODE.INTERNAL_TOKEN_INVALID'), '页面没有按 30003 分支到无权限态')
})

test('两条路径已登记进契约，白名单里不再挂账', () => {
  // 断言方向从「等等待登记」翻到「登记完成」：白名单是待办清单，
  // 契约真登记了就应该移除；留着会让门禁长期挂 WARN，真新增未登记接口时反而看不出来。
  const contract = readFileSync(join(root, '..', 'docs', 'API契约.md'), 'utf8')
  assert.ok(contract.includes('/api/graph/admin/tenants/guards'), '契约未登记 guards')
  assert.ok(contract.includes('/api/graph/admin/tenants/{tenantId}/usage'), '契约未登记 usage')
  assert.ok(!contractCheck.includes("'/graph/admin/tenants/guards'"), 'guards 已登记却仍在白名单')
  assert.ok(!contractCheck.includes("'/graph/admin/tenants/:tenantId/usage'"), 'usage 已登记却仍在白名单')
})
