#!/usr/bin/env node
// 接单闭环与信誉口径的断言：直接 import 业务模块，不复制逻辑。
// 复制一份断言里的口径，测的就是副本，改坏了源码它照样过。
import {
  ACCEPT_STAGE,
  acceptStageOf,
  ongoingAcceptWorkers,
  acceptCountOf,
  acceptAtOf,
  reputationOf,
  reputationViewOf,
  REPUTATION_TIERS
} from '../src/utils/acceptFlow.js'

const results = []
function check(name, actual, expected) {
  const a = JSON.stringify(actual)
  const e = JSON.stringify(expected)
  results.push({ name, pass: a === e, actual: a, expected: e })
}

const TASK = 'TK:9001'
const OPEN_EDGE = { id: 'E:1', source: 'WK:3001', target: TASK, type: 'ACCEPTS', props: { acceptAt: '2026-11-20 10:00:00' } }
const CLOSED_EDGE = {
  id: 'E:2',
  source: 'WK:3002',
  target: TASK,
  type: 'ACCEPTS',
  props: { acceptAt: '2026-11-10 10:00:00', validTo: '2026-11-15 10:00:00' }
}

// —— 闭环状态 ——
const stageKey = (edges, taskId = TASK) => acceptStageOf(edges, taskId).key
check('无 ACCEPTS 边 → 待接单', stageKey([]), ACCEPT_STAGE.OPEN.key)
check('只有已关闭的边 → 已结束', stageKey([CLOSED_EDGE]), ACCEPT_STAGE.CLOSED.key)
check('有未关闭的边 → 已接单', stageKey([OPEN_EDGE]), ACCEPT_STAGE.ACCEPTED.key)
check('未关闭 + 已关闭并存 → 已接单（历史段不算占用）', stageKey([CLOSED_EDGE, OPEN_EDGE]), ACCEPT_STAGE.ACCEPTED.key)
check('边指向别的任务 → 待接单', stageKey([{ ...OPEN_EDGE, target: 'TK:9002' }]), ACCEPT_STAGE.OPEN.key)
check('别的类型边不算接单', stageKey([{ ...OPEN_EDGE, type: 'REQUIRES' }]), ACCEPT_STAGE.OPEN.key)
check('validTo 为空串按未关闭', stageKey([{ ...OPEN_EDGE, props: { ...OPEN_EDGE.props, validTo: '' } }]), ACCEPT_STAGE.ACCEPTED.key)
check('edges 为 undefined 不炸', stageKey(undefined), ACCEPT_STAGE.OPEN.key)

// —— 接单者与次数 ——
check('在场接单者只取未关闭段', ongoingAcceptWorkers([CLOSED_EDGE, OPEN_EDGE], TASK), ['WK:3001'])
check('接单次数含历史段', acceptCountOf([CLOSED_EDGE, OPEN_EDGE], TASK), 2)
check('接单时刻取未关闭段', acceptAtOf([CLOSED_EDGE, OPEN_EDGE], TASK), '2026-11-20 10:00:00')
check('没有未关闭段时接单时刻为空', acceptAtOf([CLOSED_EDGE], TASK), '')

// —— 信誉 ——
check('信誉 82 → 0.82 高信誉', { ...reputationOf({ reliabilityScore: 82 }), dimensions: undefined }, {
  raw: 82,
  normalized: 0.82,
  tier: REPUTATION_TIERS[0],
  missing: false,
  dimensions: undefined
})
check('信誉 55 → 中信誉', reputationOf({ reliabilityScore: 55 }).tier.label, '中信誉')
check('信誉 20 → 低信誉', reputationOf({ reliabilityScore: 20 }).tier.label, '低信誉')
check('信誉超 100 夹到 1', reputationOf({ reliabilityScore: 137 }).normalized, 1)
check('信誉负数夹到 0', reputationOf({ reliabilityScore: -12 }).normalized, 0)
check('缺 reliabilityScore 标记缺失', reputationOf({}).missing, true)
check('缺 reliabilityScore 不拿 ratingScore 兜底', reputationOf({ ratingScore: 4.2 }).missing, true)
check('props 为空不炸', reputationOf(null).missing, true)
check('非数字信誉标记缺失', reputationOf({ reliabilityScore: 'unknown' }).missing, true)

// —— 双分项信誉（K-01）：合成分与两个分项各自独立，不得互相顶替 ——
const repVo = { workerId: 'WK:3001', reputation: 0.63, ratingQuality: 0.82, pagerankReputation: 0.41, evidenceCount: 7, coldStart: false, scorer: 'reputation-pagerank-v1', reasons: ['7 次有效履约'] }
const repView = reputationViewOf(repVo)
check('双分项：两个维度都取出', repView.dimensions.map((d) => d.key), ['ratingQuality', 'pagerankReputation'])
check('双分项：评价质量取值', repView.dimensions[0].value, 0.82)
check('双分项：认可分取值', repView.dimensions[1].value, 0.41)
check('双分项：合成分独立保留', repView.normalized, 0.63)
check('双分项：维度标签可读', repView.dimensions.map((d) => d.label), ['评价质量', '被谁认可'])
check('双分项：冷启动透传', reputationViewOf({ ...repVo, coldStart: true }).coldStart, true)
check('缺合成分但有分项时不判缺失', reputationViewOf({ ratingQuality: 0.7 }).missing, false)
check('分项缺一个只少一个', reputationViewOf({ reputation: 0.5, ratingQuality: 0.7 }).dimensions.length, 1)
check('全缺才判缺失', reputationViewOf({}).missing, true)
check('非数字分项当缺失不当 0', reputationViewOf({ reputation: 0.5, ratingQuality: 'x' }).dimensions.length, 0)

// —— 与演示数据联调：确认演示图里真能推出接单闭环，而不是只有单元断言漂亮 ——
// mock.js 依赖 dayjs，这里动态引入，缺依赖时明确报错而不是假装通过
let mock
try {
  mock = await import('../src/utils/mock.js')
} catch (e) {
  console.error('FAIL 无法加载演示数据模块：' + e.message)
  process.exit(1)
}
const view = mock.mockGraph('TASK', 'TK:9001', 1, '')
check('演示任务图：有当前接单者 → 已接单', acceptStageOf(view.edges, 'TK:9001').key, ACCEPT_STAGE.ACCEPTED.key)
check('演示任务图：接单者为 WK:3001', ongoingAcceptWorkers(view.edges, 'TK:9001'), ['WK:3001'])
check('演示任务图：历史接单 2 次（含已关闭段）', acceptCountOf(view.edges, 'TK:9001'), 2)
const workerNode = view.nodes.find((n) => n.id === 'WK:3001')
check('演示任务图：接单者节点带信誉且可归一化', reputationOf(workerNode?.props).normalized, 0.82)
const noRep = view.nodes.find((n) => n.id === 'WK:3003')
check('演示任务图：缺信誉的接单者标记缺失', reputationOf(noRep?.props).missing, true)

const past = mock.mockGraph('TASK', 'TK:9001', 1, '2026-11-01T00:00:00+08:00')
check('演示任务图：asOf 早于当前接单段 → 待接单', acceptStageOf(past.edges, 'TK:9001').key, ACCEPT_STAGE.OPEN.key)

const failed = results.filter((r) => !r.pass)
for (const r of results) {
  if (r.pass) console.log('PASS ' + r.name)
  else console.error('FAIL ' + r.name + ' :: 实际 ' + r.actual + ' 期望 ' + r.expected)
}
console.log('[接单闭环自检] ' + (results.length - failed.length) + '/' + results.length + ' 通过')
if (failed.length) process.exit(1)
