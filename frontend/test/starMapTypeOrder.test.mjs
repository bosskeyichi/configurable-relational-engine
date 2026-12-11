// 3D 星图的类型顺序与色表必须跟着场景走，不能只认校园六类。
// 判据是可执行的：企业场景的 5 类实体要拿到 5 个不同的档位与可区分的颜色。
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { TYPE_ORDER, typeOrder, typeRank, buildLayout } from '../src/components/star-map/layout.js'
import { GRAPH_COLORS, graphTypeColors } from '../src/utils/constants.js'

// 企业场景的实体清单（/scene/current 下发的 graphLabel 顺序）
const ENTERPRISE_TYPES = ['Employee', 'Department', 'Project', 'Skill', 'Client']
// 医院场景：五类实体里有四类在校园静态表里查不到
const HOSPITAL_TYPES = ['Patient', 'Doctor', 'Visit', 'Department', 'Diagnosis']

test('企业场景的 5 类实体拿到 5 个不同的类型档位', () => {
  const ranks = ENTERPRISE_TYPES.map((t) => typeRank(t, ENTERPRISE_TYPES))
  assert.equal(new Set(ranks).size, ENTERPRISE_TYPES.length, '类型档位重复：' + ranks.join(','))
  // 档位必须落在 [0, 类型数) 内，越界说明退回了未知类型兜底档
  for (const r of ranks) assert.ok(r >= 0 && r < ENTERPRISE_TYPES.length, '档位越界：' + r)
})

test('医院场景的 5 类实体同样各自成档', () => {
  const ranks = HOSPITAL_TYPES.map((t) => typeRank(t, HOSPITAL_TYPES))
  assert.equal(new Set(ranks).size, HOSPITAL_TYPES.length)
})

test('企业场景 5 类实体的颜色不全相同，且全部取自既有色板', () => {
  const colors = graphTypeColors(ENTERPRISE_TYPES)
  const palette = Object.values(GRAPH_COLORS)
  const picked = ENTERPRISE_TYPES.map((t) => colors[t])
  assert.equal(picked.every(Boolean), true, '有类型没拿到颜色')
  assert.equal(new Set(picked).size > 1, true, '5 类实体挤在同一个颜色上')
  for (const c of picked) assert.ok(palette.includes(c), '颜色不在既有色板内：' + c)
})

test('超出色板容量时按序循环复用，不新造色值', () => {
  const many = ['T1', 'T2', 'T3', 'T4', 'T5', 'T6', 'T7', 'T8']
  const colors = graphTypeColors(many)
  const palette = Object.values(GRAPH_COLORS)
  for (const t of many) assert.ok(palette.includes(colors[t]), '出现色板外的颜色：' + colors[t])
  assert.equal(colors.T7, colors.T1, '第 7 类应复用第 1 类的颜色')
})

test('调用方没传类型清单时退回校园静态表，未知类型落到末档', () => {
  assert.deepEqual(typeOrder(), TYPE_ORDER)
  assert.deepEqual(typeOrder([]), TYPE_ORDER)
  // 校园场景原有的顺序不能变：老数据的环内扇区位置要稳定
  assert.deepEqual(TYPE_ORDER.map((t) => typeRank(t)), TYPE_ORDER.map((_, i) => i))
  assert.equal(typeRank('Employee'), TYPE_ORDER.length)
})

test('布局按传入的类型顺序分区：同类型相邻，不同类型不混档', () => {
  const nodes = []
  const edges = []
  // 中心 + 20 个邻居，四类各 5 个，交错插入
  nodes.push({ id: 'C', label: 'Employee', name: '中心', props: {} })
  const types = ['Employee', 'Department', 'Project', 'Client']
  for (let i = 0; i < 20; i++) {
    nodes.push({ id: 'N' + i, label: types[i % 4], name: '节点' + i, props: {} })
    edges.push({ id: 'E' + i, source: 'C', target: 'N' + i, type: 'REL' })
  }
  const data = { nodes, edges, stats: {}, types }
  const laid = buildLayout(data)
  // 同一环内，按类型档位排好序的节点在角度上应聚成连续扇区：
  // 逐个检查「档位变化」的次数不超过类型数（跨环不影响，这里只看一跳环）
  const ring1 = nodes
    .filter((n) => n.id !== 'C')
    .map((n) => ({ label: n.label, p: laid.positions.get(n.id) }))
    .filter((x) => x.p.ring === 1)
    .sort((a, b) => Math.atan2(a.p.z, a.p.x) - Math.atan2(b.p.z, b.p.x))
  let switches = 0
  for (let i = 1; i < ring1.length; i++) {
    if (typeRank(ring1[i].label, types) !== typeRank(ring1[i - 1].label, types)) switches++
  }
  assert.ok(switches <= types.length, '类型扇区被打散，切换次数 ' + switches)
})

test('同一份数据两次布局逐点相同（传了类型也不引入随机）', () => {
  const nodes = ENTERPRISE_TYPES.flatMap((label, t) =>
    Array.from({ length: 4 }, (_, i) => ({ id: label + ':' + i, label, name: label + i, props: {} }))
  )
  const edges = nodes.slice(1).map((n, i) => ({ id: 'E' + i, source: nodes[0].id, target: n.id, type: 'REL' }))
  const data = { nodes, edges, stats: {}, types: ENTERPRISE_TYPES }
  const a = buildLayout(data)
  const b = buildLayout(JSON.parse(JSON.stringify(data)))
  for (const [id, p] of a.positions) {
    const q = b.positions.get(id)
    assert.ok(q && q.x === p.x && q.y === p.y && q.z === p.z, '布局不确定：' + id)
  }
})
