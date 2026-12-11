// 排班冲突检测页的取数契约与空态契约。
//
// 为什么这些断言值得写：这一页的价值全在「数据来自当前场景的子图」。
// 一旦有人为了演示方便写死医生名单或节点编号，页面在换场景后照样报同一批冲突，
// 而这种回退在界面上看不出来——它只会显得「数据很稳定」。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const root = join(here, '..')
const read = (p) => readFileSync(join(root, p), 'utf8')

const view = read('src/views/hospital/ConflictView.vue')
const router = read('src/router/index.js')
const scenePack = JSON.parse(readFileSync(join(root, '..', 'config/engine/scenes/hospital.json'), 'utf8'))

test('实体与节点编号来自场景下发，不在页面里写死', () => {
  // 取数入口必须是场景接口 + 图查询
  assert.ok(view.includes('sceneApi.current'), '没有走场景接口取实体清单')
  assert.ok(view.includes('graphApi.graph'), '没有走图查询取子图')
  // 实体按 key 匹配，图标签与示例编号从配置读
  assert.ok(view.includes("entityByKey(types, 'doctor')"), '医生实体没有按 key=doctor 匹配')
  assert.ok(view.includes("entityByKey(types, 'department')"), '科室实体没有按 key=department 匹配')
  assert.ok(view.includes('doctor.graphLabel') && view.includes('dept.graphLabel'), '图标签没有从配置取')
  assert.ok(view.includes('doctor.sampleId') && view.includes('dept.sampleId'), '示例编号没有从配置取')
  // 硬编码编号的典型形态：DR:0001 / CD:6001 这类带前缀字面量
  assert.equal(/['"`](DR|CD|VS|PT):[0-9]/.test(view), false, '页面里出现了硬编码的节点编号')
  assert.equal(/centerId:\s*['"][0-9]/.test(view), false, '图查询用了写死的 centerId')
})

test('三种错误态分开说：没有实体、没有节点、接口失败', () => {
  assert.ok(view.includes("state.value = 'no-entity'"), '缺少「场景没有对应实体」分支')
  assert.ok(view.includes("state.value = 'no-node'"), '缺少「图里没有节点」分支')
  assert.ok(view.includes("state.value = 'error'"), '缺少「接口失败」分支')
  assert.ok(view.includes('本场景暂无可展示的排班数据，请先灌演示数据'), '缺少约定的空态文案')
  // 三个业务码各有一句可执行的说明，不能都落到同一句「请稍后重试」
  assert.ok(view.includes('code === 40002'), '40002 没有单独翻译')
  assert.ok(view.includes('code === 60004'), '60004 没有单独翻译')
  assert.ok(view.includes('code === 99999'), '99999 没有单独翻译')
  const notes = view.match(/return '[^']+'/g) || []
  assert.ok(new Set(notes).size >= 3, '错误文案没有按码区分')
})

test('冲突判定按图节点属性，且字段名有候选表', () => {
  // 两条冲突规则都要在页面里真实存在
  assert.ok(view.includes('同科室同时段多人'), '缺少同科室同时段多人规则')
  assert.ok(view.includes('单人同日多班'), '缺少单人同日多班规则')
  // 字段名不能只认一个：演示生成器与真实数据源给的名字不一致
  assert.ok(view.includes("['department', 'deptName'"), '科室字段没有候选表')
  assert.ok(view.includes("['shiftName', 'shift'"), '班次字段没有候选表')
  // 缺字段时要说明「无从判断」，不能显示成 0 冲突
  assert.ok(view.includes('暂无该排班数据'), '缺数时没有如实标注')
  assert.ok(view.includes('冲突无从判断'), '缺班次明细时没有说明无法判定')
})

test('动效走 @/motion 的 enterStagger，每屏不超过三处', () => {
  assert.ok(view.includes("from '@/motion'"), '没有从 @/motion 引入动效')
  assert.ok(view.includes('enterStagger('), '没有使用 enterStagger')
  assert.equal(/from\s+['"]gsap['"]/.test(view), false, '直接 import 了 gsap')
  assert.equal(/from\s+['"]motion-v['"]/.test(view), false, '直接 import 了 motion-v')
  const sel = view.match(/selector:\s*'([^']+)'/)
  assert.ok(sel, 'enterStagger 没有指定 selector')
  const count = sel[1].split(',').filter((s) => s.trim()).length
  assert.ok(count <= 3, '入场元素超过 3 个：' + sel[1])
})

test('路由登记与场景 nav 的 page key 对齐', () => {
  assert.ok(router.includes("path: 'hospital/conflict'"), '路由缺少 hospital/conflict')
  assert.ok(router.includes("name: 'hospital-conflict'"), '路由 name 不对')
  assert.ok(router.includes("import('@/views/hospital/ConflictView.vue')"), '路由没有指向新页面')
  assert.ok(
    /page: 'conflict'/.test(router) && /title: '排班冲突检测'/.test(router),
    '路由 meta 的标题或 page key 不对'
  )
  // 菜单是否出现由 meta.page 与场景 ui.nav 比对决定，两边 key 必须一致
  const nav = scenePack.ui && scenePack.ui.nav ? scenePack.ui.nav : []
  assert.ok(nav.includes('conflict'), '医院场景包的 ui.nav 里没有 conflict，菜单不会出现该页')
})
