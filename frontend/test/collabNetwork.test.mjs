// 项目协作网络的回归断言：取数路径、指标口径与三种空态钉成可执行事实。
// 直接执行视图里的纯函数段，避免只靠字符串锚点放过「代码在、逻辑错」。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const frontendRoot = join(here, '..')
const view = readFileSync(join(frontendRoot, 'src', 'views', 'enterprise', 'CollabNetworkView.vue'), 'utf8')
const router = readFileSync(join(frontendRoot, 'src', 'router', 'index.js'), 'utf8')

const start = view.indexOf('// collab-network:pure:start')
const end = view.indexOf('// collab-network:pure:end')
assert.ok(start > 0 && end > start, '协作页缺少可测试的纯函数段')
const pureBlock = view.slice(start, end)
const api = new Function(
  pureBlock + String.fromCharCode(10) + 'return { buildProjectRows, buildRelationRows, mergeGraphs, densityOf }'
)()

const node = (id, label, props) => ({ id, label, props: props || {} })
const edge = (type, source, target, props) => ({ type, source, target, props: props || {} })

const nodes = [
  node('PJ:0300', 'Project', { name: '关系引擎二期', memberCount: 2 }),
  node('PJ:0301', 'Project', { name: '客户数据治理' }),
  node('PJ:0302', 'Project', { name: '单人项目', memberCount: 1 }),
  node('E:1001', 'Employee', { name: '陈立', projectCount: 3, collabCount: 12, performanceScore: 88.5 }),
  node('E:1002', 'Employee', { name: '周敏', projectCount: 2, collabCount: 5, performanceScore: 62 }),
  node('E:1003', 'Employee', { name: '李航', projectCount: 4, collabCount: 21, performanceScore: 92 }),
]

const edges = [
  edge('WORKS_ON', 'E:1001', 'PJ:0300'),
  edge('WORKS_ON', 'E:1002', 'PJ:0300'),
  edge('WORKS_ON', 'E:1003', 'PJ:0301'),
  edge('WORKS_ON', 'E:1001', 'PJ:0302'),
  edge('COLLABORATES', 'E:1001', 'E:1002', { weight: 0.8 }),
  // 无向关系两个方向各存一条时只能算一次
  edge('COLLABORATES', 'E:1002', 'E:1001', { weight: 0.8 }),
  // 跨项目协作不属于任何单个项目的内部密度
  edge('COLLABORATES', 'E:1001', 'E:1003', { weight: 0.6 }),
]

test('参与人数优先取项目属性，缺失时回落到参与项目关系', () => {
  const rows = api.buildProjectRows(nodes, edges)
  const byName = new Map(rows.map((r) => [r.name, r]))
  assert.equal(byName.get('关系引擎二期').memberCount, 2)
  assert.equal(byName.get('关系引擎二期').memberEstimated, false)
  // 没有 memberCount 属性时按 WORKS_ON 计数，不能显示 0
  assert.equal(byName.get('客户数据治理').memberCount, 1)
  assert.equal(byName.get('客户数据治理').memberEstimated, true)
  assert.equal(byName.get('单人项目').memberCount, 1)
})

test('协作密度只统计两端都在项目内的协作关系，并按两两配对数归一', () => {
  const rows = api.buildProjectRows(nodes, edges)
  const byName = new Map(rows.map((r) => [r.name, r]))
  // 两人一条协作：1 / C(2,2)=1 → 100%
  assert.equal(byName.get('关系引擎二期').collabCount, 1)
  assert.equal(byName.get('关系引擎二期').densityText, '100.0%')
  // 单人项目没有配对数，密度不存在，不能写成 0%
  assert.equal(byName.get('单人项目').density, null)
  assert.equal(byName.get('单人项目').densityText, '—')
})

test('人均参与项目取成员属性均值，缺属性时不编造', () => {
  const rows = api.buildProjectRows(nodes, edges)
  const byName = new Map(rows.map((r) => [r.name, r]))
  assert.equal(byName.get('关系引擎二期').avgProjectText, '2.5')
  assert.equal(byName.get('单人项目').avgProjectText, '3.0')
  assert.equal(byName.get('客户数据治理').avgProjectText, '4.0')
})

test('协作关系按无向对去重，权重缺失显示未记录', () => {
  const project = api.buildProjectRows(nodes, edges).find((r) => r.name === '关系引擎二期')
  const rows = api.buildRelationRows(nodes, edges, project.memberIds)
  assert.equal(rows.length, 1)
  assert.equal(rows[0].weightText, '0.80')
  assert.equal(rows[0].performanceText, '88.5 / 62.0')

  const noWeight = api.buildRelationRows(
    [node('E:1', 'Employee', { name: '甲' }), node('E:2', 'Employee', { name: '乙' })],
    [edge('COLLABORATES', 'E:1', 'E:2')],
    ['E:1', 'E:2']
  )
  assert.equal(noWeight[0].weightText, '未记录')
  assert.equal(noWeight[0].performanceText, '未记录')
})

test('两次子图按节点 id 与「起点+类型+终点」合并去重', () => {
  const merged = api.mergeGraphs([
    { nodes: [node('E:1', 'Employee'), node('PJ:1', 'Project')], edges: [edge('WORKS_ON', 'E:1', 'PJ:1')] },
    { nodes: [node('E:1', 'Employee'), node('E:2', 'Employee')], edges: [edge('WORKS_ON', 'E:1', 'PJ:1'), edge('COLLABORATES', 'E:1', 'E:2')] },
  ])
  assert.equal(merged.nodes.length, 3)
  assert.equal(merged.edges.length, 2)
})

test('页面不硬编码节点 id，中心取自场景下发的实体清单', () => {
  const script = view.match(/<script[^>]*>([\s\S]*?)<\/script>/)[1]
  // 组织架构页曾经写死 E:0001，换来一次必然的 40002；这里不允许再出现具体编号
  assert.equal(/['"]E:\d+['"]|['"]PJ:\d+['"]|\b1001\b/.test(script), false, '协作页硬编码了节点 id')
  assert.match(script, /sceneApi\.current\(\)/)
  assert.match(script, /entityOf\(currentScene\?\.entityTypes, 'employee'\)/)
  assert.match(script, /entityOf\(currentScene\?\.entityTypes, 'project'\)/)
  assert.match(script, /centerOf\(employee\)/)
  assert.match(script, /centerOf\(project\)/)
  assert.match(script, /sampleId/)
  assert.match(script, /graphLabel/)
})

test('三种空态分开说，错误码按码翻译', () => {
  // 场景没有对应实体
  assert.match(view, /这个场景没有/)
  assert.match(view, /项目协作网络属于企业场景/)
  // 图里没有节点
  assert.ok(view.includes('本场景暂无可展示的协作数据，请先灌演示数据'))
  // 接口失败按码翻译
  assert.match(view, /code === 40002/)
  assert.match(view, /40002 节点不存在/)
  assert.match(view, /code === 60004/)
  assert.match(view, /60004 图未就绪/)
  assert.match(view, /code === 99999/)
  assert.match(view, /99999/)
})

test('入场编排不超过每屏 3 个元素，且只走 @/motion', () => {
  const calls = view.match(/(enterStagger|heroAssemble)\s*\([\s\S]{0,400}?\)/g) || []
  assert.ok(calls.length > 0, '协作页没有调用入场动效')
  for (const call of calls) {
    const selectorMatch = call.match(/selector:\s*'([^']+)'/)
    if (!selectorMatch) continue
    const count = selectorMatch[1].split(',').filter((s) => s.trim()).length
    assert.ok(count <= 3, '入场编排有 ' + count + ' 个元素，超过每屏 3 个')
  }
  assert.match(view, /import \{ enterStagger \} from '@\/motion'/)
  assert.equal(/from\s+['"]gsap['"]/.test(view), false, '协作页直接 import 了 gsap')
})

test('路由登记为行业视图并与组织架构同权限', () => {
  assert.match(router, /path: 'enterprise\/collab'/)
  assert.match(router, /name: 'enterprise-collab'/)
  assert.match(router, /@\/views\/enterprise\/CollabNetworkView\.vue/)
  assert.match(router, /title: '项目协作网络'/)
  assert.match(router, /icon: 'Connection'/)
  assert.match(router, /group: '行业视图'/)
  assert.match(router, /page: 'collab'/)
  /* EMPLOYEE 也在白名单里：这一页是给企业内部人看的项目协作网络，
   * 只放 ADMIN/TEACHER 会让员工点进来看到「无权访问」。
   * 断言用宽松匹配，避免再因为多一个合法角色就整条挂掉。 */
  assert.match(router, /enterprise\/collab[\s\S]{0,420}roles: \[[^\]]*ROLE\.EMPLOYEE[^\]]*\]/)
  assert.match(router, /enterprise\/collab[\s\S]{0,420}roles: \[[^\]]*ROLE\.ADMIN[^\]]*\]/)
})
