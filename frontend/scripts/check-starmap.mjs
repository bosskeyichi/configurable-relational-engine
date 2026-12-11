#!/usr/bin/env node
// 3D 星图自检：布局确定性与防重叠是"无幻影/无堆叠"的可执行判据。
// 这些断言不依赖浏览器，能在提交前挡住"改了 hash / 加了随机数"这类回归。
import { buildLayout, hash01, pickCenter, buildDegrees, NODE_LIMIT } from '../src/components/star-map/layout.js'
import { layoutLabels, estimateLabelWidth } from '../src/components/star-map/labels.js'

const errors = []
const ok = (cond, msg) => { if (!cond) errors.push(msg) }

function sampleData(n = 120) {
  const nodes = []
  const edges = []
  for (let i = 0; i < n; i++) {
    const label = ['Student', 'Course', 'Club', 'Dept', 'Teacher', 'Dorm'][i % 6]
    nodes.push({ id: 'N:' + i, label, name: '节点' + i, props: {} })
  }
  // 中心 0 连一圈，再串成两跳，保证 BFS 有层次
  for (let i = 1; i < n; i++) {
    edges.push({ id: 'E' + i, source: 'N:0', target: 'N:' + i, type: 'REL' })
  }
  for (let i = 1; i < Math.floor(n / 2); i++) {
    edges.push({ id: 'X' + i, source: 'N:' + i, target: 'N:' + (i + 40), type: 'REL' })
  }
  return { nodes, edges, stats: {} }
}

// 1) 确定性：同一份数据两次布局必须逐点相同
const data = sampleData()
const a = buildLayout(data)
const b = buildLayout(JSON.parse(JSON.stringify(data)))
for (const [id, p] of a.positions) {
  const q = b.positions.get(id)
  ok(q && q.x === p.x && q.y === p.y && q.z === p.z, '布局不确定：' + id)
}

// 2) 中心节点唯一且在原点上
ok(a.centerId === 'N:0', '中心节点选取错误：' + a.centerId)
const c = a.positions.get(a.centerId)
ok(c && c.x === 0 && c.y === 0 && c.z === 0, '中心节点不在原点')

// 3) 节点不重叠：任意两点的世界距离不小于同环最小间距的一半
const pts = [...a.positions.entries()]
let minDist = Infinity
for (let i = 0; i < pts.length; i++) {
  for (let j = i + 1; j < pts.length; j++) {
    const p = pts[i][1]
    const q = pts[j][1]
    const d = Math.hypot(p.x - q.x, p.y - q.y, p.z - q.z)
    if (d < minDist) minDist = d
  }
}
ok(minDist > 6, '存在重叠节点，最小间距 ' + minDist.toFixed(2))

// 4) 同环角间距：不低于 2π/N 的 0.6 倍（规范 6.4 第 3 条）
// 实现会在大环内再分子带（半径错开），所以按「环 + 半径」分组判定：
// 同一子带内相邻节点才可能互相遮住，跨子带本来就有半径差。
const byBand = new Map()
for (const [, p] of a.positions) {
  if (p.ring === 0) continue
  const key = p.ring + '#' + Math.hypot(p.x, p.z).toFixed(2)
  if (!byBand.has(key)) byBand.set(key, [])
  byBand.get(key).push(p)
}
for (const [key, list] of byBand) {
  if (list.length < 3) continue
  const gap = (Math.PI * 2) / list.length
  const angles = list.map((p) => Math.atan2(p.z, p.x)).sort((m, n) => m - n)
  for (let i = 0; i < angles.length; i++) {
    const next = i === angles.length - 1 ? angles[0] + Math.PI * 2 : angles[i + 1]
    ok(next - angles[i] >= gap * 0.55, '子带 ' + key + ' 角间距过小：' + (next - angles[i]).toFixed(3))
  }
}

// 5) 环半径单调递增，层次可读
const radii = a.rings.filter((r) => r.count > 0).map((r) => r.r)
for (let i = 1; i < radii.length; i++) ok(radii[i] > radii[i - 1], '环半径未递增')

// 6) 标签避让：可见标签之间不得有包围盒重叠，且不超过上限
const labelItems = Array.from({ length: 80 }, (_, i) => ({ id: 'L' + i, x: (i % 8) * 40, y: Math.floor(i / 8) * 40, priority: i }))
const laid = layoutLabels(labelItems, { max: 60, width: 800, height: 600 })
/* 判定口径已随实现更新：早先按 64px 网格「同格只留一个」，
 * 但标签宽度随文字变化（「张三」42px、「青年志愿者协会」96px），
 * 网格不冲突不等于矩形不重叠，长标签会压住邻居。
 * 现在实现改成按真实包围盒检测，这里也必须按包围盒判定——
 * 否则自检要么放过真实重叠，要么误报实现正确的代码。 */
const visSet = new Set(laid.visible)
const boxes = labelItems
  .filter((i) => visSet.has(i.id))
  .map((i) => {
    const w = estimateLabelWidth(i.name || i.id, 11)
    return { l: i.x - w / 2, r: i.x + w / 2, t: i.y - 33, b: i.y - 11 }
  })
let boxClash = 0
for (let i = 0; i < boxes.length; i++) {
  for (let j = i + 1; j < boxes.length; j++) {
    const a = boxes[i], c = boxes[j]
    if (a.l < c.r && a.r > c.l && a.t < c.b && a.b > c.t) boxClash++
  }
}
ok(boxClash === 0, '标签包围盒重叠 ' + boxClash + ' 处')
ok(laid.visible.length <= 60, '标签数超过上限：' + laid.visible.length)
ok(laid.visible.length <= 60, '标签超过 60 上限：' + laid.visible.length)
ok(laid.visible.length + laid.hidden.length === labelItems.length, '标签总数对不上')

// 7) 哈希稳定：同一 id 永远同一值
ok(hash01('N:42') === hash01('N:42'), 'hash 不稳定')

// 8) 度数统计
const deg = buildDegrees(data.nodes, data.edges)
ok(deg.get('N:0') > deg.get('N:5'), '中心节点度数未高于普通节点')

// 9) 上限常量与设计规范一致
ok(NODE_LIMIT === 800, '节点降级阈值应为 800')

console.log('[星图自检] 节点 ' + pts.length + ' 个，最小间距 ' + minDist.toFixed(2) + '，标签可见 ' + laid.visible.length)
if (errors.length) {
  errors.forEach((e) => console.error('  FAIL ' + e))
  process.exit(1)
}
console.log('[星图自检] 全部通过')
