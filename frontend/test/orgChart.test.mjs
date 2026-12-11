// 组织树修复的回归断言：卡片形态、重名消歧与部门指标口径钉成可执行事实。
// 直接执行视图里的纯函数段，避免只靠字符串锚点放过「代码在、逻辑错」。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const frontendRoot = join(here, '..')
const repoRoot = resolve(frontendRoot, '..')
const orgNode = readFileSync(join(frontendRoot, 'src', 'components', 'OrgNode.vue'), 'utf8')
const view = readFileSync(join(frontendRoot, 'src', 'views', 'enterprise', 'OrgChartView.vue'), 'utf8')

const start = view.indexOf('// org-chart:pure:start')
const end = view.indexOf('// org-chart:pure:end')
assert.ok(start > 0 && end > start, '组织页缺少可测试的纯函数段')
const pureBlock = view.slice(start, end)
const api = new Function(
  pureBlock + String.fromCharCode(10) + 'return { buildOrgTree, buildDeptRows, makeLabels }'
)()

test('组织节点是卡片且可用键盘展开', () => {
  assert.match(orgNode, /<button[^>]+class="org-card"/)
  assert.match(orgNode, /aria-expanded/)
  assert.match(orgNode, /aria-controls/)
  assert.match(orgNode, /<style scoped>/)
  assert.doesNotMatch(orgNode, /<div[^>]+class="org-card"[^>]+@click/)
  assert.ok(orgNode.includes('list-style: none'))
  assert.ok(orgNode.includes('background: var(--card)'))
  assert.ok(orgNode.includes('border-radius: var(--r-md)'))
  assert.ok(orgNode.includes('box-shadow: var(--shadow-1)'))
})

test('组织页按图统计部门指标，不再渲染占位横线', () => {
  assert.ok(view.includes('buildDeptRows(nodes.value, edges.value, statsNow.value)'))
  assert.ok(view.includes('buildOrgTree(nodes.value, edges.value)'))
  assert.ok(view.includes('在岗人数按部门隶属关系统计'))
  assert.ok(!view.includes("headcount: n.props?.headcount ?? '-'"))
  assert.ok(!view.includes("avgTenure: n.props?.avgTenure != null ? Number(n.props.avgTenure).toFixed(1) : '-'"))
  assert.ok(!view.includes('未生成业务属性'))
})

test('重名节点按业务标识消歧', () => {
  const nodes = [
    { id: 'E:0001', label: 'Employee', props: { name: '员工1' } },
    { id: 'E:0002', label: 'Employee', props: { name: '员工1' } },
  ]
  const labels = api.makeLabels(nodes)
  assert.equal(labels.get('E:0001'), '员工1（E0001）')
  assert.equal(labels.get('E:0002'), '员工1（E0002）')

  const roots = api.buildOrgTree(nodes, [
    { type: 'REPORTS_TO', source: 'E:0002', target: 'E:0001' },
  ])
  assert.equal(roots.length, 1)
  assert.equal(roots[0].name, '员工1（E0001）')
  assert.equal(roots[0].children.length, 1)
  assert.equal(roots[0].children[0].name, '员工1（E0002）')
  assert.notEqual(roots[0].name, roots[0].children[0].name)
})

test('18 个部门都能得到在岗人数与平均司龄', () => {
  const nowMs = Date.parse('2026-12-01T00:00:00Z')
  const nodes = []
  for (let i = 1; i <= 18; i += 1) {
    const id = 'DPT:' + String(i).padStart(4, '0')
    const props = { name: '部门' + i }
    if (i === 1) {
      props.headcount = 46
      props.avgTenure = 31.5
    }
    nodes.push({ id, label: 'Department', props })
  }
  nodes.push(
    { id: 'E:0001', label: 'Employee', props: { name: '员工1', tenureMonths: 12 } },
    { id: 'E:0002', label: 'Employee', props: { name: '员工2', tenureMonths: 24 } },
    { id: 'E:0003', label: 'Employee', props: { name: '员工3', tenureMonths: 36 } },
    { id: 'E:0004', label: 'Employee', props: { name: '员工4' } },
  )
  const edges = [
    { type: 'MEMBER_OF', source: 'E:0001', target: 'DPT:0002', validFrom: '2026-01-01T00:00:00Z' },
    { type: 'MEMBER_OF', source: 'E:0002', target: 'DPT:0002', validFrom: '2026-01-01T00:00:00Z' },
    { type: 'MEMBER_OF', source: 'E:0003', target: 'DPT:0003', validFrom: '2026-01-01T00:00:00Z' },
    { type: 'MEMBER_OF', source: 'E:0004', target: 'DPT:0004', validFrom: '2026-06-01T00:00:00Z' },
  ]

  const rows = api.buildDeptRows(nodes, edges, nowMs)
  assert.equal(rows.length, 18)
  assert.ok(rows.every((r) => Number.isFinite(Number(r.headcount))))
  assert.ok(rows.every((r) => Number.isFinite(Number(r.avgTenure))))
  assert.ok(!JSON.stringify(rows).includes('"-"'))
  assert.equal(rows[0].headcount, 46)
  assert.equal(rows[0].avgTenure, '31.5')
  assert.equal(rows[1].headcount, 2)
  assert.equal(rows[1].avgTenure, '18.0')
  assert.ok(rows[0].headcount >= rows[1].headcount)
  assert.ok(rows.some((r) => r.estimated))
})

const demoPath = join(repoRoot, 'config', 'engine', 'demo', 'enterprise.demo.json')
const demoPresent = existsSync(demoPath)

test('企业演示数据的部门指标不是占位值', { skip: demoPresent ? false : '企业演示数据由相邻任务提供' }, () => {
  const demo = JSON.parse(readFileSync(demoPath, 'utf8'))
  const departments = (demo.entities || []).filter((e) => e.type === 'department')
  const employees = (demo.entities || []).filter((e) => e.type === 'employee')
  assert.ok(departments.length > 0, '企业演示数据缺少部门实体')
  assert.ok(employees.length > 0, '企业演示数据缺少员工实体')
  for (const dept of departments) {
    const attrs = dept.attributes || {}
    assert.ok(Number.isFinite(Number(attrs.headcount)), dept.id + ' 缺少在岗人数')
    assert.ok(Number.isFinite(Number(attrs.avgTenure)), dept.id + ' 缺少平均司龄')
  }
  for (const emp of employees) {
    const attrs = emp.attributes || {}
    assert.ok(Number.isFinite(Number(attrs.tenureMonths)), emp.id + ' 缺少司龄月数')
  }
})
