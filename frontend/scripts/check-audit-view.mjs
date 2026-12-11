#!/usr/bin/env node
// 审计面板口径断言：直接 import 业务模块，不复制逻辑。
import {
  AUDIT_CATEGORY_ORDER,
  STUCK_AFTER_MINUTES,
  MAX_PAGE_SIZE,
  classify,
  summarize,
  filterRecords,
  paginate,
  distinctValues,
  parseTime,
  truncateDetail
} from '../src/utils/auditView.js'

const results = []
function check(name, actual, expected) {
  const a = JSON.stringify(actual)
  const e = JSON.stringify(expected)
  results.push({ name, pass: a === e, actual: a, expected: e })
}

const nowIso = new Date().toISOString()
const oldIso = new Date(Date.now() - (STUCK_AFTER_MINUTES + 10) * 60000).toISOString()

const REC = [
  { eventKey: 'k1', sceneId: 'campus', eventType: 'TAKES', occurredAt: '2026-11-20 10:00:00', status: 'APPLIED' },
  { eventKey: 'k2', sceneId: 'campus', eventType: 'JOINS', occurredAt: '2026-11-21 10:00:00', status: 'FAILED', detail: 'x' },
  { eventKey: 'k3', sceneId: 'campus', eventType: 'JOINS', occurredAt: '2026-11-22 10:00:00', status: 'PENDING', updatedAt: nowIso },
  { eventKey: 'k4', sceneId: 'service-dispatch', eventType: 'ACCEPTS', occurredAt: '2026-11-23 10:00:00', status: 'PENDING', updatedAt: oldIso },
  { eventKey: 'k5', sceneId: 'service-dispatch', eventType: 'ACCEPTS', occurredAt: '2026-11-24 10:00:00', status: 'WEIRD' }
]

// —— 分类（设计 §2.1 五类）——
check('APPLIED → 写入成功', classify(REC[0]).key, 'APPLIED')
check('FAILED → 失败', classify(REC[1]).key, 'FAILED')
check('PENDING 且在阈值内 → 处理中', classify(REC[2]).key, 'PENDING')
check('PENDING 超阈值 → 卡死', classify(REC[3]).key, 'STUCK')
check('后端 stuck 标记优先', classify({ status: 'PENDING', stuck: true, updatedAt: nowIso }).key, 'STUCK')
check('未知 status 不归类', classify(REC[4]), null)
check('空记录不归类', classify(null), null)
check('小写 status 也能认', classify({ status: 'applied' }).key, 'APPLIED')
check('PENDING 无时间戳算处理中', classify({ status: 'PENDING' }).key, 'PENDING')

// —— 统计 ——
const sum = summarize(REC, 87)
check('五类恒在且顺序固定', sum.counts.map((c) => c.key), AUDIT_CATEGORY_ORDER)
check('写入成功计数', sum.counts[0].count, 1)
check('处理中计数', sum.counts[1].count, 1)
check('卡死计数', sum.counts[2].count, 1)
check('失败计数', sum.counts[3].count, 1)
check('重复投递取独立数据源', sum.counts[4].count, 87)
check('未归入单独计数', sum.unclassified, 1)
check('总数 = 事件行 + 重复投递', sum.total, 92)
check('已知分母剔除未归入与重复投递', sum.known, 4)
check('成功率按事件行分母算', sum.appliedRate, 0.25)
// 幂等保护生效时重复投递会很多，若计入分母，成功率会被砸穿——这条锁住该口径
check(
  '重复投递不拉低成功率',
  summarize([{ status: 'APPLIED' }, { status: 'APPLIED' }], 98).appliedRate,
  1
)
check('不传重复投递数为 0', summarize(REC).counts[4].count, 0)
check('空数据成功率不编造', summarize([]).appliedRate, null)
check('空数据五类仍恒在', summarize([]).counts.length, 5)

// —— 过滤 ——
check('不传条件保留全部', filterRecords(REC, {}).length, 5)
check('按场景过滤', filterRecords(REC, { sceneId: 'campus' }).length, 3)
check('按事件类型过滤', filterRecords(REC, { eventType: 'ACCEPTS' }).length, 2)
check('按 status 过滤', filterRecords(REC, { status: 'PENDING' }).length, 2)
check('按分类过滤（卡死）', filterRecords(REC, { category: 'STUCK' }).length, 1)
check('场景与类型同时命中', filterRecords(REC, { sceneId: 'campus', eventType: 'JOINS' }).length, 2)
check('时间左闭', filterRecords(REC, { from: '2026-11-22 10:00:00' }).length, 3)
check('时间右开', filterRecords(REC, { to: '2026-11-22 10:00:00' }).length, 2)
check('区间两端', filterRecords(REC, { from: '2026-11-21 10:00:00', to: '2026-11-23 10:00:00' }).length, 2)
check('过滤不匹配返回空', filterRecords(REC, { sceneId: 'nope' }).length, 0)
check('空串场景视为不过滤', filterRecords(REC, { sceneId: '' }).length, 5)
check('无时间记录在时间过滤下被排除', filterRecords([{ status: 'APPLIED' }], { from: '2026-01-01' }).length, 0)

// —— 分页 ——
const p1 = paginate(REC, 1, 2)
check('第 1 页条数', p1.items.length, 2)
check('总页数', p1.pages, 3)
check('总数', p1.total, 5)
check('第 3 页只剩 1 条', paginate(REC, 3, 2).items.length, 1)
check('越界页返回空而不是报错', paginate(REC, 9, 2).items.length, 0)
check('页码非法回落到 1', paginate(REC, 0, 2).page, 1)
check('空数据也有 1 页', paginate([], 1, 20).pages, 1)
check('size 超上限收敛到 200', paginate(REC, 1, 9999).size, MAX_PAGE_SIZE)
check('收敛时置 clamped', paginate(REC, 1, 9999).clamped, true)
check('未超限不置 clamped', paginate(REC, 1, 20).clamped, false)

// —— 下拉取值与时间 ——
check('场景去重且有序', distinctValues(REC, 'sceneId'), ['campus', 'service-dispatch'])
check('事件类型去重且有序', distinctValues(REC, 'eventType'), ['ACCEPTS', 'JOINS', 'TAKES'])
check('缺字段不产生空选项', distinctValues([{ sceneId: '' }, {}], 'sceneId'), [])
check('空格时间可解析', typeof parseTime('2026-11-20 10:00:00'), 'number')
check('非法时间返回 null', parseTime('not-a-date'), null)
check('空值返回 null', parseTime(''), null)

// —— detail 截断（设计 §2.3：库里 512，对外 200）——
check('短 detail 不截断', truncateDetail('boom'), 'boom')
check('长 detail 截到 200 加省略', truncateDetail('x'.repeat(300)).length, 201)
check('空 detail 返回空串', truncateDetail(null), '')

const failed = results.filter((r) => !r.pass)
for (const r of results) {
  if (r.pass) console.log('PASS ' + r.name)
  else console.error('FAIL ' + r.name + ' :: 实际 ' + r.actual + ' 期望 ' + r.expected)
}
console.log('[审计面板自检] ' + (results.length - failed.length) + '/' + results.length + ' 通过')
if (failed.length) process.exit(1)
