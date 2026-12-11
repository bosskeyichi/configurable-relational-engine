// 浏览器门禁的断言与实现对齐契约。
//
// 为什么这类断言必须存在：浏览器门禁跑不起来时（没起服务、没装浏览器）它是绿的还是红的
// 没人知道，而「改了实现忘了改断言」和「为了让门禁通过而放宽判据」在 diff 里长得一样。
// 这里把两件事都钉住：
//   1. 锚点必须真实存在于对应组件里——写错选择器的断言会永远超时，或者永远通过；
//   2. 判据不能退化成「元素存在即通过」——空态与错误态在视觉上共用 .state-block，
//      只看元素存在等于把「加载失败」判成「正常空态」。

import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const root = join(here, '..')
const readSrc = (p) => readFileSync(join(root, 'src', p), 'utf8')
const readScript = (p) => readFileSync(join(root, 'scripts', p), 'utf8')

const ui = readScript('check-ui.mjs')
const roles = readScript('check-roles.mjs')
const portrait = readSrc('views/student/PortraitView.vue')
const warnings = readSrc('views/admin/WarningsView.vue')
const forbidden = readSrc('views/ForbiddenView.vue')

/** 脚本里是否还有某个片段。用 includes 而不是正则：这些锚点本身就带引号与括号，转义容易写错。 */
const has = (src, text) => src.includes(text)

// —— F-02：画像空态锚点 ——

test('check-ui 不再断言已删除的 .portrait-empty', () => {
  assert.equal(has(ui, '.portrait-empty'), false, 'check-ui 仍引用 .portrait-empty（该容器已不存在）')
  // 反向确认：实现里确实没有这个类，锚点必须跟着实现走
  assert.equal(has(portrait, '.portrait-empty'), false)
})

test('画像空态判据能区分「无档案」与「加载失败」', () => {
  // 两者共用 .state-block，只判元素存在会把失败判成通过，所以必须有文案判据
  assert.ok(has(ui, "mustContain: ['没有个人画像']"), '缺少「无档案」的正向文案判据')
  assert.ok(has(ui, "mustNotContain: ['画像没能加载出来']"), '缺少「加载失败」的排除判据')
  // 判据里的文案必须在组件里真实存在，否则断言永远失败
  assert.ok(has(portrait, '没有个人画像'), 'PortraitView 里没有「没有个人画像」这句文案')
  assert.ok(has(portrait, '画像没能加载出来'), 'PortraitView 里没有错误态标题')
})

// —— F-03：预警中心空态与表格互斥 ——

test('预警中心同时接受表格与空态，并排除错误态', () => {
  const start = ui.indexOf("name: '预警中心'")
  const end = ui.indexOf("name: '用户权限'")
  assert.ok(start > 0 && end > start, '找不到预警中心的期望条目')
  const block = ui.slice(start, end)
  assert.ok(has(block, "anchors: ['.el-table, .state-block']"), '锚点没有同时接受表格与空态')
  assert.ok(has(block, "forbidSelectors: ['.note-line.danger']"), '没有排除错误态容器')
  // 两条路径都必须在组件里真实存在
  assert.ok(has(warnings, 'v-else-if="!rows.length"'), 'WarningsView 没有空态分支')
  assert.ok(has(warnings, '<el-table v-else'), 'WarningsView 没有表格分支')
  assert.ok(has(warnings, 'note-line danger'), 'WarningsView 没有错误态容器')
})

test('判据执行器真的会用 mustContain / forbidSelectors', () => {
  assert.ok(has(ui, 'of p.forbidSelectors || []'), '没有遍历 forbidSelectors')
  assert.ok(has(ui, 'of p.mustContain || []'), '没有遍历 mustContain')
  assert.ok(has(ui, 'of p.mustNotContain || []'), '没有遍历 mustNotContain')
})

// —— F-05：就绪判定不用固定 sleep ——

test('check-ui 的页面就绪不靠固定 sleep', () => {
  assert.equal(has(ui, 'await page.waitForTimeout(2200)'), false, '仍保留 2.2s 固定等待')
  assert.ok(has(ui, 'async function waitPageReady'), '缺少 waitPageReady')
  assert.ok(has(ui, 'page.waitForSelector(ready, { timeout: READY_TIMEOUT })'), '就绪判定没有等真实元素')
  assert.ok(has(ui, "page.waitForURL((u) => !/#\\/login/"), '登录成功判据没有等离开登录页')
})

test('check-roles 的图谱就绪等真实信号（中心 ID 有值 + 节点数已出）', () => {
  assert.equal(has(roles, 'await page.waitForTimeout(2600)'), false, '仍保留 2.6s 固定等待')
  assert.ok(has(roles, 'page.waitForFunction'), '缺少 waitForFunction 就绪判定')
  assert.ok(has(roles, '节点'), '就绪判定没有等节点数出现')
})

test('两个脚本的超时只是上限，可通过环境变量放宽', () => {
  for (const [name, src] of [['check-ui.mjs', ui], ['check-roles.mjs', roles]]) {
    assert.ok(has(src, 'UI_READY_TIMEOUT'), name + ' 没有可配置的就绪超时')
    assert.ok(has(src, "Number(process.env.UI_READY_TIMEOUT || "), name + ' 的超时没有默认值')
  }
})

// —— F-06：403 文案 ——

test('check-roles 断言当前实现的无权访问文案', () => {
  assert.equal(has(roles, '没有这个页面的访问权限'), false, 'check-roles 仍断言旧文案')
  assert.ok(has(roles, '没有这个页面的权限'), 'check-roles 没有断言权限口径文案')
  // 文案已迁到共享函数：视图只负责调用，原文断言落在 sceneX 单测里
  assert.ok(has(forbidden, 'refusalText(route.query.need)'), 'ForbiddenView 没走共享文案函数')
  assert.equal(has(forbidden, '当前账号没有这个页面的权限。权限由管理员'), false, '视图里仍有写死的权限文案')
})

// —— 判据没有被放宽：正向断言仍然存在 ——

test('关键判据没有被删除（不是靠放宽通过）', () => {
  // 三态回归的硬判据：8 位学号、节点数 > 0、标签 > 0、403 无角色枚举
  for (const text of ['nodeCount > 0', 'labels > 0', '无权访问页出现角色枚举', '的中心节点不是业务学号']) {
    assert.ok(has(roles, text), '三态回归缺少判据：' + text)
  }
  // 界面实走的硬判据：无权访问、关键元素、内部编号泄漏
  for (const text of ['应以无权访问结束', '缺少关键元素', '界面出现内部编号']) {
    assert.ok(has(ui, text), '界面实走缺少判据：' + text)
  }
})

test('控制台白名单只放行「未就绪」类诊断，不吞运行时错误', () => {
  // 60004 是「画像还在生成」，属正常等待；放行它不能顺带放行任意错误
  const start = ui.indexOf('const IGNORE = [')
  const end = ui.indexOf('const problems = []')
  assert.ok(start > 0 && end > start, '找不到 IGNORE 白名单')
  const ignore = ui.slice(start, end)
  assert.ok(has(ignore, '60004'), '白名单没有覆盖 60004')
  // 通配项会让所有控制台错误静默：白名单里每一项都必须是具体模式
  const entries = ignore.split('\n').filter((l) => l.trim().startsWith('/'))
  assert.ok(entries.length > 0, '白名单为空')
  for (const line of entries) {
    assert.ok(line.length > 12, '白名单出现过短的模式（疑似通配）：' + line.trim())
  }
  // pageerror 与页面异常不在白名单内，必须照常记录
  assert.ok(has(ui, "page.on('pageerror'"), '没有监听页面异常')
})
